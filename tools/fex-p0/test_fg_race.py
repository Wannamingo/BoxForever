"""Race duration, display timestamps, in-game stops and errors."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_race as race


def sample():
    return dict(sha="qa", layer=race.bench.v.FULL_PKG + " SurfaceView",
                stamps=[i * 33333333 for i in range(1901)], t0=1000.0, t1=1063.34,
                continuous=True, failures=[], temp=[33.1, 33.2], thermal=[[10.0, 33.4]],
                readings=[dict(t=1.5, action="gas", speed=0), dict(t=6.9, action="turn1", speed=40),
                          dict(t=61.1, action="gas", speed=-1)],
                counters=["1001.1 queued: real=28.0 midpoints=2.0 total=30.0 fps, scene-fallbacks=1",
                          "1061.1 queued: real=24.0 midpoints=4.0 total=29.0 fps, scene-fallbacks=0"])


class RaceTests(unittest.TestCase):
    def test_partial_minute(self):
        r = race.analyze(sample())
        self.assertEqual(len(r["minutes"]), 1)
        self.assertEqual(r["fps"], 30.0)
        self.assertEqual(r["windows"], 2)
        self.assertEqual(r["minutes"][0]["windows"], 1)
        self.assertEqual(r["minutes"][0]["samples"], 2)
        self.assertEqual((r["moving"], r["unknown"], r["over100"]), (1, 1, 0))
        self.assertEqual(r["peak_temp"], 33.4)
        self.assertEqual(r["below25"], 1)
        self.assertEqual(r["longest_below25"], 1)

    def test_stall_and_error(self):
        data = sample()
        data["counters"].append("1011.0 VK_ERROR_DEVICE_LOST")
        del data["stamps"][49:58]
        r = race.analyze(data)
        self.assertEqual(len(r["long_gaps"]), 1)
        self.assertEqual((r["over100"], r["over250"], len(r["errors"])), (1, 1, 1))

    def test_reading_order(self):
        data = sample()
        data["readings"].reverse()
        with self.assertRaises(ValueError):
            race.analyze(data)


if __name__ == "__main__":
    unittest.main()
