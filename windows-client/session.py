"""One ADB shell process, two forwarded sockets, no local recording."""

import os
from collections import deque
from contextlib import contextmanager
from pathlib import Path
import queue
import re
import socket
import struct
import subprocess
import sys
import threading

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / ".deps"))
sys.path.insert(0, str(HERE.parent))

import av
from av.video.reformatter import VideoReformatter
from PIL import Image
from tools import probe


def adb_output(*args):
    return subprocess.check_output(["adb", *args], text=True, errors="replace", timeout=12).strip()


def select_device():
    # Pin the same transport for every forward, shell and cleanup operation.
    serial = adb_output("get-serialno")
    if not serial or serial == "unknown":
        raise RuntimeError("Connect one authorized Android device or set ANDROID_SERIAL.")
    os.environ["ANDROID_SERIAL"] = serial
    return adb_output("shell", "getprop", "ro.product.model")


def launchable_packages():
    packages = {"com.android.settings"}
    try:
        output = adb_output("shell", "cmd", "package", "query-activities", "--brief",
                            "--components", "-a", "android.intent.action.MAIN",
                            "-c", "android.intent.category.LAUNCHER")
        packages.update(re.findall(r"^([A-Za-z0-9_.]+)/[^\s]+", output, re.MULTILINE))
    except (OSError, subprocess.SubprocessError) as error:
        print(f"Cannot list apps: {error}")
    return packages


def focused_package(output, display_id):
    """Return an empty name only for an explicitly empty virtual display."""
    selected = False
    for line in output.splitlines():
        match = re.match(r"\s*Display: mDisplayId=(\d+)\b", line)
        if match:
            selected = int(match[1]) == display_id
        elif selected and "mFocusedApp=" in line:
            value = line.partition("mFocusedApp=")[2].strip()
            if value == "null":
                return ""
            found = re.search(r"\s([A-Za-z0-9_.]+)/", value)
            return found[1] if found else None
    return None


def check_focus(display_id, generation, results):
    # A virtual display with no launcher can retain the last app's pixels
    # after Back. Inspect only the focus for this display, off the UI thread.
    try:
        state = adb_output("shell", "dumpsys window displays | grep -E 'Display: mDisplayId=|mFocusedApp='")
        package = focused_package(state, display_id)
        if package is not None:
            results.put((generation, package))
    except (OSError, subprocess.SubprocessError):
        # OEMs may not expose this diagnostic. Apps remains available manually.
        return


@contextmanager
def server(notices):
    proc = subprocess.Popen(
        ["adb", "shell", "CLASSPATH=/data/local/tmp/server.dex", "app_process", "/",
         "com.dexclone.server.Main"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, errors="replace",
    )
    ready = threading.Event()

    def monitor():
        for line in proc.stdout:
            print(line.rstrip(), flush=True)
            if "Waiting for ADB video and control connections" in line:
                ready.set()
            if "dropping event" in line or "rejected event" in line:
                notices.put("Android declined remote input. Check the server console.")
            elif any(s in line for s in ("No launchable component", "Error:", "am start failed")):
                notices.put("Could not open this app. Choose another app.")

    reader = threading.Thread(target=monitor, daemon=True)
    reader.start()
    try:
        for _ in range(150):
            if ready.wait(0.1):
                break
            if proc.poll() is not None:
                raise RuntimeError("Server exited. Close any other Smart-DeX session and retry.")
        else:
            raise TimeoutError("Android server did not start within 15 seconds.")
        yield
    finally:
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.terminate()
            proc.wait(timeout=3)
        reader.join(timeout=1)
        proc.stdout.close()


class Control:
    def __init__(self, channel):
        self.channel = channel
        self.seq = 0
        self.buttons = 0
        self.last_position = (0, 0)

    def send(self, kind, data=b""):
        self.seq = (self.seq + 1) & 0xffff
        self.channel.sendall(probe.CONTROL.pack(kind, 0, self.seq, len(data)) + data)

    def launch(self, package):
        if not re.fullmatch(r"[A-Za-z0-9_.]+", package):
            raise ValueError("Invalid package")
        self.send(probe.LAUNCH_APP, package.encode("ascii"))

    def mouse(self, action, button, point):
        if action:
            bit = 1 << (button - 1)
            if bool(self.buttons & bit) == (action == 1):
                return
            self.buttons ^= bit
        self.last_position = point
        self.send(1, struct.pack(">BBHii", action, button, self.buttons, *point))

    def release(self):
        for button in (1, 2, 3):
            if self.buttons & (1 << (button - 1)):
                self.mouse(2, button, self.last_position)

    def scroll(self, point, delta, horizontal=False):
        h, v = (delta, 0) if horizontal else (0, delta)
        self.send(2, struct.pack(">iiff", *point, h, v))

    def key(self, code, meta=0):
        for action in (0, 1):
            self.send(3, struct.pack(">BBHII", action, 0, 0, code, meta))

    def text(self, value):
        self.send(4, value.encode("utf-8"))


class Pictures:
    """Decode every reference frame, but resize only the most recent picture."""

    def __init__(self, errors):
        self.errors = errors
        self.frame = None
        self.size = None
        self.ready = deque(maxlen=1)
        self.changed = threading.Event()
        self.stopped = False
        self.worker = threading.Thread(target=self.convert, name="dex-resize", daemon=True)

    def submit(self, frame):
        self.frame = frame
        if self.size:
            self.changed.set()

    def resize(self, size):
        # Rerender even if a stationary app stops producing frames.
        self.size = size
        self.changed.set()

    def close(self):
        self.stopped = True
        self.changed.set()
        self.worker.join(timeout=2)

    def convert(self):
        scaler = VideoReformatter()
        try:
            while True:
                self.changed.wait()
                self.changed.clear()
                if self.stopped:
                    return
                frame, size = self.frame, self.size
                if frame is None or not size:
                    continue
                w, h = size
                rgb = scaler.reformat(frame, width=w, height=h, format="rgb24",
                                       interpolation="FAST_BILINEAR", threads=4)
                plane = rgb.planes[0]
                # Respect the row stride at non-aligned window widths.
                image = Image.frombytes("RGB", size, plane, "raw", "RGB", plane.line_size, 1)
                if size == self.size:
                    self.ready.append(image)
        except (OSError, ValueError, RuntimeError, av.FFmpegError) as error:
            self.errors.put(f"Video conversion failed: {error}")


def decode(video, pictures, errors):
    """Drain the socket continuously even while the window is resizing."""
    try:
        video.settimeout(None)  # An unchanged screen can stay silent indefinitely.
        decoder = av.CodecContext.create("h264", "r")
        decoder.thread_count = 1
        config = b""
        with video.makefile("rb") as source:
            while True:
                header = source.read(probe.FRAME.size)
                if len(header) != probe.FRAME.size:
                    raise EOFError("Video stream closed.")
                size, flags, _ = probe.FRAME.unpack(header)
                if not 0 < size <= probe.MAX_FRAME_BYTES or flags & ~3:
                    raise ValueError("Invalid video frame header.")
                data = source.read(size)
                if len(data) != size:
                    raise EOFError("Incomplete video frame.")
                if flags & probe.CONFIG and not flags & probe.KEYFRAME:
                    config += data
                    if len(config) > 1024 * 1024:
                        raise ValueError("Oversized H.264 configuration.")
                    continue
                packet = av.Packet(config + data)
                config = b""
                for frame in decoder.decode(packet):
                    pictures.submit(frame)
    except (OSError, EOFError, ValueError, av.FFmpegError) as error:
        errors.put(str(error))


@contextmanager
def connect():
    model = select_device()
    packages = launchable_packages()
    notices = queue.SimpleQueue()
    with probe.forwards(), server(notices), probe.connect() as (video, control, info):
        control.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        control.settimeout(2)
        try:
            yield model, packages, video, Control(control), info, notices
        finally:
            for channel in (control, video):
                try:
                    channel.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
