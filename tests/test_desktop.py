"""Windows client tests. No ADB device or interactive window required."""

import queue
import socket
import struct
import sys
import threading
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows-client"))

try:
    from desktop import Desktop, app_list, map_point, viewport
    from session import Control, Pictures, av, decode, focused_package
except ModuleNotFoundError as exc:
    if exc.name not in ("av", "PIL", "tkinter"):
        raise
    raise unittest.SkipTest("Install the Windows client dependencies to run desktop tests") from exc


class DesktopTests(unittest.TestCase):
    def test_letterboxing_and_drag(self):
        source = (1920, 1080)
        box = viewport(1280, 854, source)
        self.assertEqual(box, (0, 94, 1280, 720))
        self.assertIsNone(map_point((0, 93), box, source))
        self.assertEqual(map_point((640, 454), box, source), (960, 540))
        self.assertEqual(map_point((-30, 960), box, source, clamp=True), (0, 1079))
        self.assertIsNone(map_point((1280, 454), box, source))

    def test_pointer_packets_and_button_release(self):
        channel = Mock()
        control = Control(channel)
        control.mouse(1, 1, (120, 80))
        control.mouse(0, 0, (130, 90))
        control.mouse(1, 3, (130, 90))
        control.release()
        control.release()
        packets = [struct.unpack(">BBHIBBHii", c.args[0]) for c in channel.sendall.call_args_list]
        self.assertEqual([p[2] for p in packets], [1, 2, 3, 4, 5])
        self.assertEqual([p[4:7] for p in packets], [
            (1, 1, 1), (0, 0, 1), (1, 3, 5), (2, 1, 4), (2, 3, 0)])
        self.assertEqual(packets[-1][-2:], (130, 90))

    def test_motion_burst_sends_only_latest_position_before_release(self):
        app = Desktop.__new__(Desktop)
        app.root = Mock()
        app.control = Control(Mock())
        app.screen = object()
        app.hover = app.pending_move = None
        app.show_apps = False
        app.box = (0, 54, 960, 540)
        app.source = (1920, 1080)
        app.control.mouse(1, 1, (100, 100))
        for x in range(100, 200):
            app.move(SimpleNamespace(x=x, y=150, widget=app.screen))
        app.root.after.assert_called_once()
        app.release(SimpleNamespace(x=210, y=155, num=1, widget=app.screen))
        messages = app.control.channel.sendall.call_args_list
        self.assertEqual(len(messages), 3)
        self.assertEqual(struct.unpack(">BBHii", messages[1].args[0][8:]), (0, 0, 1, 398, 300))
        self.assertEqual(struct.unpack(">BBHii", messages[2].args[0][8:]), (2, 1, 0, 420, 310))

    def test_keyboard_scroll_and_launch(self):
        channel = Mock()
        control = Control(channel)
        control.key(4)
        control.scroll((500, 300), -1.5)
        control.text("Hello")
        control.launch("com.android.settings")
        with self.assertRaises(ValueError):
            control.launch("not a package")
        packets = [c.args[0] for c in channel.sendall.call_args_list]
        self.assertEqual([p[0] for p in packets], [3, 3, 2, 4, 6])
        self.assertEqual([packets[0][8], packets[1][8]], [0, 1])
        self.assertEqual(struct.unpack(">iiff", packets[2][8:]), (500, 300, 0, -1.5))
        self.assertEqual(packets[-1][8:], b"com.android.settings")

    def test_focus_is_display_specific(self):
        output = (" Display: mDisplayId=0 (organized)\n mFocusedApp=ActivityRecord{abc u0 launcher/.Home}\n"
                  " Display: mDisplayId=12 (organized)\n mFocusedApp=null\n"
                  " Display: mDisplayId=123 (organized)\n mFocusedApp=ActivityRecord{d u0 test.app/.Main}\n")
        self.assertEqual(focused_package(output, 12), "")
        self.assertEqual(focused_package(output, 123), "test.app")
        self.assertIsNone(focused_package(output, 1))
        self.assertIsNone(focused_package("unexpected OEM output", 12))

    def test_app_order_and_names(self):
        apps = app_list({"org.example.notes", "com.android.settings", "com.coloros.calculator"})
        self.assertEqual([name for name, _ in apps], ["Settings", "Calculator", "Notes"])

    def test_resize_reuses_idle_frame_and_bounds_queue(self):
        errors = queue.SimpleQueue()
        pictures = Pictures(errors)
        pictures.worker.start()
        self.addCleanup(pictures.close)
        frame = av.VideoFrame(320, 180, "yuv420p")
        for plane in frame.planes:
            plane.update(bytes([128]) * plane.buffer_size)
        pictures.submit(frame)
        for size in [(320, 180), (257, 145)]:
            pictures.resize(size)
            deadline = time.monotonic() + 3
            while time.monotonic() < deadline and (not pictures.ready or pictures.ready[-1].size != size):
                if not errors.empty():
                    self.fail(errors.get())
                time.sleep(0.005)
            self.assertEqual(len(pictures.ready), 1)
            self.assertEqual(pictures.ready[-1].size, size)
            self.assertEqual(pictures.ready[-1].getpixel((0, 0)), pictures.ready[-1].getpixel((0, size[1]-1)))

    def test_disconnect_and_bad_lengths_do_not_hang_decoder(self):
        for header in (b"", struct.pack(">IIQ", 2**32 - 1, 0, 0), struct.pack(">IIQ", 100, 0, 0)):
            errors = queue.SimpleQueue()
            video, peer = socket.socketpair()
            with video, peer:
                peer.sendall(header)
                peer.shutdown(socket.SHUT_WR)
                worker = threading.Thread(target=decode, args=(video, Mock(), errors), daemon=True)
                worker.start()
                worker.join(2)
                self.assertFalse(worker.is_alive())
                self.assertTrue(errors.get_nowait())


if __name__ == "__main__":
    unittest.main()
