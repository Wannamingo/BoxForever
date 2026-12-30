"""Motion selection and false-colour checks for paired contour captures."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_contours as fc


def gray(*values):
    return bytes(x for value in values for x in (value,) * 3)


class ContourTests(unittest.TestCase):
    def test_motion_and_gradient(self):
        for a, c, count in [(gray(0, 0), gray(50, 50), 0), (gray(0, 0), gray(0, 47), 0),
                            (gray(0, 0), gray(8, 48), 1), (gray(0, 0), gray(9, 48), 0)]:
            data = fc.score(a, a, c, c, 2, 1)
            self.assertEqual(data["pixels"], count)
            self.assertEqual(data["before"]["distinct"], 0)

    def test_row_boundary(self):
        a = gray(100, 100, 100, 100)
        c = gray(110, 75, 149, 110)
        self.assertEqual(fc.score(a, a, c, c, 2, 2)["pixels"], 0)

    def test_outside_and_ambiguity(self):
        a, c = gray(30, 30), gray(30, 110)
        r = fc.score(a, gray(30, 135), gray(30, 70), c, 1, 2)
        self.assertEqual(r["before"], dict(out12=1, out24=1, mixed=1, distinct=1))
        self.assertEqual(r["after"], dict(out12=0, out24=0, mixed=1, distinct=1))
        r = fc.score(a, gray(30, 122), gray(30, 134), c, 1, 2)
        self.assertEqual(r["before"]["out12"], 0)
        self.assertEqual(r["after"]["out24"], 0)
        self.assertEqual(r["after"]["out12"], 1)

    def test_invalid_size(self):
        with self.assertRaises(ValueError):
            fc.score(b"", b"", b"", b"", 2, 2)


if __name__ == "__main__":
    unittest.main()
