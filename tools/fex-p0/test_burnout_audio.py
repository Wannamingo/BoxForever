"""Offline regression checks for the Burnout 3 audio report."""
import copy
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import burnout_audio as audio


def track(underruns):
    row = f"12 yes 10 1 2 A 0 1 3 48000 3 1 2 -inf 0 0 0 0 3848 3848 A {underruns} 0 179.1"
    return dict(track=12, row=row, rate=48000, underruns=underruns)


def line(sec, short, missing):
    return (f"{sec}.100 10 20 I BoxForever-QA: playback: ns={sec * 1000000000} "
            f"guest={sec * 60} queued={sec * 59} short={short} missing={missing}")


class AudioTest(unittest.TestCase):
    def test_device_underruns(self):
        r = {"pid": "10", "audio": [track(3), track(4), track(8)]}
        self.assertEqual(audio.audio_track(r), 5)
        for bad in (None, track(0), dict(track(8), rate=44100), dict(track(8), track=20)):
            other = copy.deepcopy(r)
            other["audio"][-1] = bad
            with self.assertRaises(ValueError):
                audio.audio_track(other)

    def test_separate_boot_from_drive(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "drive.log"
            lines = [line(1, 0, 0)] + [line(i, 2, 1024) for i in range(2, 18)] + [line(18, 3, 1280)]
            path.write_text("\n".join(lines), encoding="utf-8")
            r = dict(pid="10", t0=2, t1=19, diag=lines[1:])
            counters = audio.check_log(path, r)
            self.assertEqual(counters["pre_missing"], 1024)
            self.assertEqual(counters["total_missing"], 1280)
            periods = audio.playback(r)
            self.assertEqual(sum(p[-1] for p in periods), 256)
            with self.assertRaises(ValueError):
                audio.check_log(path, dict(r, diag=lines[1:-1]))
            path.write_text("\n".join(lines + ["output stream lost"]), encoding="utf-8")
            with self.assertRaises(ValueError):
                audio.check_log(path, r)

    def test_incomplete_race(self):
        import json
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "run.json"
            for seconds, holes in [(599, []), (700, [100]), (901, [])]:
                path.write_text(json.dumps(dict(t1=seconds, t0=0, holes=holes)), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "duration"):
                    audio.continuous(path)


if __name__ == "__main__":
    unittest.main()
