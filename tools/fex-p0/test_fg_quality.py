"""Verify the RGBA8 and packed A2B10G10R10 readback analysis."""
from pathlib import Path
import struct
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_quality as q


class TripletTest(unittest.TestCase):
    def test_channels(self):
        raw = struct.pack("<5I", 17, 0, 0xFF0080FF, (3 << 30) | (512 << 10) | 1023, 0xFF0080FF)
        r, planes = q.inspect(raw, 1, 1)
        self.assertEqual(planes, [bytes([255, 128, 0])] * 3)
        self.assertEqual((r["stable"], r["drift"], r["current_matches"]), (1, 0, 1))

    def test_motion_and_fallback(self):
        for flag, mid in [(0, 512), (1, 1023)]:
            r, _ = q.inspect(struct.pack("<5I", 42, flag, 0, mid << 20, 0xFF0000), 1, 1)
            self.assertEqual((r["changed"], r["distinct"], r["current_matches"]), (1, 1 - flag, flag))
            self.assertEqual(r["fallback"], flag)

    def test_static_drift(self):
        row, _ = q.inspect(struct.pack("<5I", 19, 0, 0, 48, 1), 1, 1)
        self.assertEqual((row["stable"], row["drift"]), (1, 1))

    def test_invalid_input(self):
        for raw in (bytes(19), struct.pack("<5I", 4, 2, 0, 0, 0)):
            with self.assertRaises(ValueError):
                q.inspect(raw, 1, 1)


if __name__ == "__main__":
    unittest.main()
