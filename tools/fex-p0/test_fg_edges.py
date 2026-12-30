"""Sanity checks for paired GPU output analysis."""
from pathlib import Path
import struct
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_edges as e


def pixel(seq=1, fallback=0, current=100, before=150, after=50):
    def pack(red):
        return (3 << 30) | round(red * 1023 / 255)
    return struct.pack("<6I", seq, fallback, 0, pack(after), current, pack(before))


class PairTest(unittest.TestCase):
    def test_order_and_motion(self):
        row, rgb = e.inspect(pixel(), 1, 1)
        self.assertEqual([p[0] for p in rgb], [0, 150, 50, 100])
        self.assertEqual(row["changed"], 1)
        self.assertEqual(row["before"]["over24"], 1)
        self.assertEqual(row["after"]["over12"], 0)
        self.assertEqual(row["after"]["distinct"], 1)

    def test_strict_pixel_threshold(self):
        self.assertEqual(e.excursion([100, 10, 0], [88, 52, 50], [130, 40, 50]), dict(over12=0, over24=0))
        self.assertEqual(e.excursion([100, 10, 0], [76, 64, 51], [130, 40, 50]), dict(over12=1, over24=0))

    def test_exclude_fallback_from_metrics(self):
        rows = [e.inspect(raw, 1, 1)[0] for raw in (pixel(), pixel(2, 1, after=100))]
        r = e.summarize(rows)
        self.assertEqual((r["fallback"], r["changed"], r["before"]["over12"]), (1, 1, 1))
        self.assertEqual((r["before"]["bad_fallbacks"], r["after"]["bad_fallbacks"]), (1, 0))

    def test_check_static_and_sequence(self):
        row = e.inspect(pixel(current=1, after=1), 1, 1)[0]
        self.assertEqual((row["before"]["drift"], row["after"]["drift"], row["after"]["copy"]), (1, 0, 1))
        with self.assertRaises(ValueError):
            e.summarize([row, row])

    def test_bad_record(self):
        for raw in (pixel()[:-1], pixel(fallback=3), bytes(24)):
            with self.assertRaises(ValueError):
                e.inspect(raw, 1, 1)


if __name__ == "__main__":
    unittest.main()
