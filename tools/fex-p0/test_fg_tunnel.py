import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_tunnel as tunnel


def trace(on=True):
    data = dict(slot=5, gas_ms=22600, fg=on, sha="sample", t0=100, t1=120,
                layer=tunnel.bench.v.FULL_PKG + " SurfaceView",
                stamps=[i * 40000000 for i in range(501)], counters=[])
    if on:
        for i, real in enumerate((25, 20, 27, 19.9, 27.1)):
            data["counters"].append(f"{101+i}.1 queued: real={real} midpoints=3 total={real+3} fps, "
                                    "scene-fallbacks=1 gpu-us=6500 samples=3 async=3 slow=2")
    return data


class TunnelTest(unittest.TestCase):
    def test_inclusive_band_and_partial_window(self):
        row = tunnel.report([trace()])
        self.assertEqual(row["target"], dict(windows=2, real=23.5, mid=3, fallback=2, generated=6, slow=4))
        self.assertEqual(row["complete"]["windows"], 4)
        self.assertEqual((row["fps"], row["first6"], row["remaining14"]), (25, 25, 25))

    def test_old_build_has_no_slow_count(self):
        sample = trace()
        sample["counters"] = [s.split(" slow")[0] for s in sample["counters"]]
        self.assertIsNone(tunnel.report([sample])["target"]["slow"])

    def test_off_does_not_infer_real_from_display(self):
        self.assertEqual(tunnel.report([trace(False)])["target"], {"windows": 0})

    def test_no_intervals_across_gaps(self):
        sample = trace()
        del sample["counters"][1]
        self.assertEqual(tunnel.report([sample])["target"]["windows"], 0)

    def test_reject_inconsistent_traces(self):
        for invalid in [dict(fg=False), dict(counters=[]), dict(stamps=trace()["stamps"][:-1]),
                        dict(counters=trace()["counters"][::-1]),
                        dict(counters=[s.replace("slow=2", "slow=4") for s in trace()["counters"]])]:
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                tunnel.report([trace() | invalid])
        for mismatch in [dict(gas_ms=10), dict(slot=4), dict(fg=False)]:
            with self.assertRaises(ValueError):
                tunnel.report([trace(), trace() | mismatch])


if __name__ == "__main__":
    unittest.main()
