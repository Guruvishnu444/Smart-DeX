"""Run from the repository root with Python 3.12 and unittest discovery."""

import io
import socket
import struct
import subprocess
import time
import unittest
from unittest.mock import call, patch

from tools import probe


def stream_header(display=14):
    return struct.pack(">4sHH4sIIIIHH", b"DEXV", 1, 0, b"h264", 1920, 1080, 180, display, 60, 0)


def frame(flags, pts, payload):
    return struct.pack(">IIQ", len(payload), flags, pts) + payload


class ProbeTests(unittest.TestCase):
    def test_capture_over_socket(self):
        config = b"\0\0\0\1\x67\x42"
        key = b"\0\0\1\x65\xaa"
        delta = b"\0\0\0\1\x41\xbb"
        output = io.BytesIO()
        video, peer = socket.socketpair()
        with video, peer:
            peer.sendall(frame(1, 0, config) + frame(2, 400, key) + frame(0, 500, delta))
            self.assertEqual(probe.capture(video, output, seconds=0.1), (2, 1))
        self.assertEqual(output.getvalue(), config + key + delta)

    def test_retry_both_then_launch_settings(self):
        # The first accepted socket closes before a header. The second pair works.
        pairs = [socket.socketpair() for _ in range(4)]
        first_video, first_control, video, control = pairs
        for local, peer in pairs:
            self.addCleanup(local.close)
            self.addCleanup(peer.close)
        first_video[1].close()
        video[1].sendall(stream_header())
        with (patch.object(probe, "adb") as adb,
              patch.object(probe.socket, "create_connection", side_effect=[pair[0] for pair in pairs]) as create,
              patch.object(probe, "capture", return_value=(10, 1)),
              patch.object(probe.Path, "open", return_value=io.BytesIO()),
              patch("builtins.print")):
            probe.main()
        self.assertEqual([item.args[0][1] for item in create.call_args_list], [27183, 27184] * 2)
        self.assertEqual(control[1].recv(128), struct.pack(">BBHI", 6, 0, 1, 20) + b"com.android.settings")
        self.assertEqual(adb.call_args_list, [
            call("forward", "--no-rebind", "tcp:27183", "localabstract:dex_desktop_video"),
            call("forward", "--no-rebind", "tcp:27184", "localabstract:dex_desktop_control"),
            call("forward", "--remove", "tcp:27184"),
            call("forward", "--remove", "tcp:27183"),
        ])
        self.assertTrue(all(local.fileno() == -1 for local, _ in pairs))

    def test_remove_only_created_forward(self):
        failure = subprocess.CalledProcessError(1, ["adb"])
        with patch.object(probe, "adb", side_effect=[None, failure, None]) as adb:
            with self.assertRaises(subprocess.CalledProcessError), probe.forwards():
                self.fail("Both forwards should be required")
        self.assertEqual(adb.call_args_list[2:], [call("forward", "--remove", "tcp:27183")])

    def test_header_checks(self):
        self.assertIn("displayId=14", probe.parse_header(stream_header()))
        for bad in (stream_header(0), stream_header(0xffffffff), b"BAD!" + stream_header()[4:]):
            with self.assertRaises(ValueError):
                probe.parse_header(bad)

    def test_truncation(self):
        video, peer = socket.socketpair()
        with video, peer:
            peer.sendall(b"DEXV")
            peer.shutdown(socket.SHUT_WR)
            with self.assertRaises(EOFError):
                probe.read_exact(video, 32, time.monotonic() + 1)

    def test_invalid_frame(self):
        for bad in (frame(0, 1, b"bad"), struct.pack(">IIQ", 0xffffffff, 2, 0)):
            video, peer = socket.socketpair()
            with video, peer, self.assertRaises(ValueError):
                peer.sendall(bad)
                probe.capture(video, io.BytesIO(), seconds=1)


if __name__ == "__main__":
    unittest.main()
