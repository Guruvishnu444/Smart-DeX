"""Capture a ten-second H.264 sample from a running dex-desktop server."""

from contextlib import ExitStack, contextmanager
from pathlib import Path
import socket
import struct
import subprocess
import sys
import time


VIDEO_PORT = 27183
CONTROL_PORT = 27184
STREAM = struct.Struct(">4sHH4sIIIIHH")
FRAME = struct.Struct(">IIQ")
CONTROL = struct.Struct(">BBHI")
CONFIG = 1
KEYFRAME = 2
LAUNCH_APP = 6
CAPTURE_SECONDS = 10.0
CONNECT_SECONDS = 20.0
MAX_FRAME_BYTES = 64 * 1024 * 1024


def adb(*args):
    subprocess.run(["adb", *args], check=True, timeout=15)


def remove_forward(port):
    try:
        adb("forward", "--remove", f"tcp:{port}")
    except (OSError, subprocess.SubprocessError) as exc:
        print(f"Could not remove forward on port {port}: {exc}", file=sys.stderr)


@contextmanager
def forwards():
    with ExitStack() as cleanup:
        for port, name in ((VIDEO_PORT, "video"), (CONTROL_PORT, "control")):
            # Leave existing user forwards alone if either port is already in use.
            adb("forward", "--no-rebind", f"tcp:{port}", f"localabstract:dex_desktop_{name}")
            cleanup.callback(remove_forward, port)
        yield


def read_exact(stream, size, deadline):
    data = bytearray(size)
    view = memoryview(data)
    while view:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError(f"Timed out reading {size} bytes")
        stream.settimeout(remaining)
        count = stream.recv_into(view)
        if not count:
            raise EOFError(f"Video disconnected with {len(view)} bytes missing")
        view = view[count:]
    return data


def parse_header(header):
    magic, version, reserved, codec, width, height, dpi, display, fps, padding = STREAM.unpack(header)
    if (magic, version, reserved, codec, padding) != (b"DEXV", 1, 0, b"h264", 0):
        raise ValueError("Unexpected DEXV version, codec or reserved fields")
    if not (width and height and fps and 160 <= dpi <= 220 and 0 < display < 2**31):
        raise ValueError(f"Invalid stream header or unsafe displayId={display}")
    return f"DEXV v{version} h264 {width}x{height} dpi={dpi} displayId={display} fps={fps}"


@contextmanager
def connect():
    # ADB may accept a TCP connection and then close it before the abstract
    # socket exists. Retry the entire pair, never mix sockets across attempts.
    deadline = time.monotonic() + CONNECT_SECONDS
    last_error = None
    while time.monotonic() < deadline:
        with ExitStack() as sockets:
            try:
                video = sockets.enter_context(socket.create_connection(("127.0.0.1", VIDEO_PORT), 2))
                control = sockets.enter_context(socket.create_connection(("127.0.0.1", CONTROL_PORT), 2))
                raw = read_exact(video, STREAM.size, deadline)
            except (OSError, EOFError) as exc:
                last_error = exc
            else:
                print(parse_header(raw), flush=True)
                _, _, _, _, width, height, _, display_id, fps, _ = STREAM.unpack(raw)
                yield video, control, (width, height, display_id, fps)
                return
        time.sleep(0.15)
    raise TimeoutError(f"No stream header. Start the server first. Last error: {last_error}")


def capture(video, output, seconds=CAPTURE_SECONDS):
    frames = keyframes = 0
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        # Finish a frame already in flight, without waiting forever on a stalled encoder.
        try:
            header = read_exact(video, FRAME.size, deadline)
        except TimeoutError:
            break
        length, flags, _pts_us = FRAME.unpack(header)
        if not 0 < length <= MAX_FRAME_BYTES or flags & ~(CONFIG | KEYFRAME):
            raise ValueError(f"Invalid frame length={length} flags={flags}")
        payload = read_exact(video, length, deadline + 2)
        if not payload.startswith((b"\x00\x00\x01", b"\x00\x00\x00\x01")):
            raise ValueError("Expected an Annex B access unit")
        output.write(payload)
        if not flags & CONFIG or flags & KEYFRAME:
            frames += 1
        if flags & KEYFRAME:
            keyframes += 1
    if not frames:
        raise ValueError("No video frames received")
    return frames, keyframes


def main():
    target = Path("capture.h264")
    with forwards(), connect() as (video, control, _):
        package = b"com.android.settings"
        control.sendall(CONTROL.pack(LAUNCH_APP, 0, 1, len(package)) + package)
        with target.open("wb") as output:
            frames, keyframes = capture(video, output)
        print(f"{frames} frames, {keyframes} keyframes saved to {target.resolve()}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, EOFError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Probe failed: {error}")
    except KeyboardInterrupt:
        sys.exit("Probe stopped")
