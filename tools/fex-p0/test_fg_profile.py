"""Regression cases for counter coverage, filtering and missing diagnostics."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_profile as p


class ProfileTest(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(pid="42", t0=100, t1=118)

    def disc(self, i):
        return (f"{100+i} 42 20 I BoxForever-XISO: ns={i*10**9} cpu={i+100} bytes={i*10} "
                f"cpu_ns={30*i} small={i} small_ns={i} slow=0 bg={i*2} bg_bytes={i*20} "
                f"bg_ns={i*15} errors=0")

    def test_disc_windows(self):
        data = p.counters(self.run_info, [self.disc(i) for i in range(20)])
        self.assertIsNone(data["gate"])
        self.assertEqual(data["xiso"]["cpu"], 18)
        self.assertEqual(data["xiso"]["bg"], 36)
        self.assertEqual(data["xiso"]["slow"], 0)

    def test_missing_is_unknown(self):
        self.assertIsNone(p.counters(self.run_info, [])["xiso"])
        self.assertIsNone(p.counters(self.run_info, [self.disc(2)])["xiso"])

    def test_incomplete(self):
        for rows in ([self.disc(1), self.disc(16)], [self.disc(1), self.disc(2)],
                     [self.disc(1).replace(" 42 ", " 43 ")], [self.disc(1), self.disc(0)]):
            with self.assertRaises(ValueError):
                p.counters(self.run_info, rows)

    def test_gate(self):
        def row(i):
            return (f"{100+i} 42 8 I hakuX-hle-pb: report gate: {20+i} reads waited for their visibility "
                    f"tests (+1), {i*6}.5 ms in all, {i} given up, 0 at once")
        data = p.counters(self.run_info, [row(1), row(7), row(22)])
        self.assertEqual(data["gate"]["seconds"], 6)
        self.assertEqual(data["gate"]["ms"], 36)
        self.assertEqual(data["gate"]["timeouts"], 6)


if __name__ == "__main__":
    unittest.main()
