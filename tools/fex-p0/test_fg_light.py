from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_light as light


def sample(rgb, moved=20, count=45):
    # A stable background with small areas lit differently. Only a subset
    # of the changed points has a matching neighbour in the previous frame.
    a = bytearray(light.camera.q.BYTES)
    b = bytearray(len(a))
    for i, p in enumerate(light.camera.GRID[:count]):
        b[p:p+3] = bytes(rgb)
        if i < moved:
            q = p + light.camera.OFFSETS[0]
            a[q:q+3] = b[q:q+3] = bytes(rgb)
    return a, b


class LightingTest(unittest.TestCase):
    def test_only_mw_profile_can_rescue(self):
        pair = sample((55, 52, 48))
        self.assertEqual(light.classify(*pair, False), (True, False))
        self.assertEqual(light.classify(*pair), (False, True))
        # Reversing the pair exposes the black background at every sample.
        # All have a nearby black match, so the existing motion path suffices.
        self.assertEqual(light.classify(*pair[::-1], False), (False, False))
        self.assertEqual(light.classify(*pair[::-1]), (False, False))

    def test_local_motion_is_required(self):
        self.assertEqual(light.classify(*sample((55, 52, 48), moved=0)), (True, False))

    def test_cuts_chroma_and_global_flash(self):
        for rgb in [(180, 175, 179), (85, 10, 10), (91, 91, 91), (60, 39, 39)]:
            self.assertEqual(light.classify(*sample(rgb)), (True, False))
        self.assertEqual(light.classify(*sample((30, 30, 30), moved=120, count=256)), (True, False))

    def test_accepted_motion_is_not_counted_as_relighting(self):
        self.assertEqual(light.classify(*sample((52, 52, 52), moved=30)), (False, False))
        self.assertEqual(light.classify(*sample((0, 0, 0))), (False, False))

    def test_limits(self):
        self.assertTrue(light.exposure(60, 120, 8, 20, 20, 20))
        for values in [(81, 150, 7, 42, 43, 16), (60, 119, 8, 20, 20, 20),
                       (60, 120, 9, 20, 20, 20), (60, 120, 8, 19, 20, 20),
                       (60, 120, 8, 20, 19, 20), (60, 120, 8, 20, 20, 21)]:
            self.assertFalse(light.exposure(*values))

    def test_elapsed_time_uses_real_capture_length(self):
        import test_fg_tunnel
        a = test_fg_tunnel.trace() | dict(clock=[0, 6, 10, 14, 18, 22])
        result = light.drives([a], [(350.2, 370.0)])
        self.assertEqual(result["speed_pct"], 90)
        self.assertEqual(result["relit"], 0)
        self.assertEqual(result["repeat_pct"], 33.33)
        for readings in [[], [(351, 340)], [(351, 400)]]:
            with self.assertRaises(ValueError):
                light.drives([a], readings)
        with self.assertRaises(ValueError):
            light.drives([a | dict(clock=[0, 6, 10, 9, 18, 22])], [(350, 370)])

    def test_truncated_pair(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "short.pairs"
            path.write_bytes(b"short")
            with self.assertRaises(ValueError):
                light.replay(path)


if __name__ == "__main__":
    unittest.main()
