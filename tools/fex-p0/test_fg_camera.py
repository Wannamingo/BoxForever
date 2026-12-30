"""Boundary checks for the 480p ZeroFG camera-motion exception."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_camera as cam


class SceneTest(unittest.TestCase):
    def test_bounds(self):
        self.assertEqual(len(set(cam.GRID)), 256)
        self.assertGreaterEqual(min(cam.GRID) + min(cam.OFFSETS), 0)
        self.assertLess(max(cam.GRID) + max(cam.OFFSETS) + 3, cam.q.BYTES)
        with self.assertRaises(ValueError):
            cam.classify(b"", b"")

    def test_thresholds(self):
        self.assertFalse(cam.repeat(29, 0, 29, 0))
        self.assertFalse(cam.repeat(40, 144, 10, 20))
        self.assertTrue(cam.repeat(40, 144, 10, 20, reduced=False))
        self.assertTrue(cam.repeat(30, 144, 10, 14))
        self.assertTrue(cam.repeat(40, 143, 10, 40))
        self.assertTrue(cam.repeat(40, 144, 11, 40))
        self.assertTrue(cam.repeat(50, 165, 5, 29))
        self.assertTrue(cam.repeat(56, 160, 1, 56))

    def test_pan_versus_unmatched_change(self):
        a = bytearray(cam.q.BYTES)
        b = bytearray(a)
        for p in cam.GRID[:42]:
            b[p + 1] = 90
        self.assertTrue(cam.classify(a, b)["new"])
        for p in cam.GRID[:42]:
            a[p + 4 * 3 + 1] = 90
        r = cam.classify(a, b)
        self.assertEqual((r["changed"], r["matches"]), (42, 42))
        self.assertTrue(r["old"])
        self.assertFalse(r["new"])

    def test_flash_and_static(self):
        a = bytes(cam.q.BYTES)
        self.assertFalse(cam.classify(a, a)["new"])
        self.assertTrue(cam.classify(a, bytes([255]) * cam.q.BYTES)["new"])


if __name__ == "__main__":
    unittest.main()
