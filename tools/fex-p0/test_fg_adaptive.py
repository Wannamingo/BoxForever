"""Regression tests for the multi-title Rotate comparison."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_adaptive as a


class TestAdaptive(unittest.TestCase):
    def setUp(self):
        self.run_data = dict(scenario="Race", game="4541005b", fg=False, pid="1",
                             stamps=[i * 20_000_000 for i in range(1001)], counters=[],
                             meta=['0 1 hle-mode: title 4541005b: push-buffer mode',
                                   '0 1 device "Mali-G52" driver 0x8800000',
                                   '0 1 640x480 into 720x540: bilinear',
                                   '0 1 4541005B.1/slot2.hxs: done in 390 ms'],
                             clock=[0, 23.2], gas_ms=23500, load_ms=0, device_clock=True,
                             gas_start_ns=6_420_000_000, t0=8.1, t1=28.1,
                             diag=[f"{t} 1 playback: ns={t * 10**9} guest={t * 50} queued={t * 49} short=1 missing=5"
                                   for t in range(9, 29)])

    def test_driver_and_barrier(self):
        self.assertEqual(len(a.validate(self.run_data, "Race", False, False)), 19)
        with self.assertRaises(ValueError):
            a.validate(self.run_data, "Race", False, True)
        self.run_data["meta"].append("0 1 NV2A surface barriers: consumer stages on Mali-G52")
        self.assertEqual(a.validate(self.run_data, "Race", False, True)[0][1:], (50, 49, 0, 0))

    def test_reject_mismatch(self):
        for key, value in (("scenario", "Garage"), ("pid", "2"), ("fg", True), ("gas_ms", 20500),
                           ("gas_start_ns", 6_700_000_000), ("device_clock", False), ("diag", [])):
            with self.subTest(key=key), self.assertRaises(ValueError):
                a.validate(dict(self.run_data, **{key: value}), "Race", False, False)

    def test_missing_counters(self):
        self.run_data["fg"] = True
        with self.assertRaises(ValueError):
            a.validate(self.run_data, "Race", True, False)


if __name__ == "__main__":
    unittest.main()
