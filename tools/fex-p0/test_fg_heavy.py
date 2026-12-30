import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_heavy as heavy


def run(pid="17", start=100):
    rows = [f"{start+i}.123 {pid} 2 I BoxForever-QA: playback: ns={i*10**9} guest={20*i} "
            f"queued={19*i} short={i+12} missing={48*i+512}" for i in range(19)]
    audio = dict(track=1, rate=48000, underruns=3)
    return dict(sha="test", pid=pid, t0=start, t1=start+19.5, diag=rows, audio=[audio, dict(audio, underruns=4)],
                layer=heavy.bench.v.FULL_PKG + " SurfaceView", stamps=[50_000_000*i for i in range(381)],
                counters=[], fg=False, slot=6, pilot=False, gas_ms=23500, clock=[0, 22.6], speeds=[0, 53])


class HeavyTest(unittest.TestCase):
    def test_pool_complete_windows_only(self):
        result = heavy.summarize([run(), run("20", 140)])
        self.assertEqual((result["guest_fps"], result["queued_original"]), (20, 19))
        self.assertEqual((result["silence_ms"], result["short_callbacks"]), (36, 36))
        self.assertEqual((result["worst_ms"], result["system_underruns"]), (50, 2))

    def test_no_invented_guest_rate_on_legacy_off(self):
        result = heavy.summarize([dict(run(), diag=[])])
        self.assertEqual(result["fps"], 20)
        self.assertNotIn("guest_fps", result)

    def test_gap_threshold(self):
        item = run()
        for i in (12, 72):
            item["stamps"].pop(i)
        item["stamps"][12] += 1
        self.assertEqual(heavy.summarize([item])["over100"], 1)

    def test_reject_incomplete_or_reset_counters(self):
        for bad in ([], run()["diag"][:1], run()["diag"][:10], run()["diag"][::2], run("15")["diag"],
                    run()["diag"][:-1] + [run()["diag"][-1].replace("short=30", "short=0")]):
            with self.assertRaises(ValueError):
                heavy.playback(dict(run(), diag=bad))

    def test_reject_inconsistent_drive(self):
        for change in (dict(pilot=True), dict(slot=5), dict(fg=True), dict(speeds=[0, 0]), dict(speeds=[-1, 70]),
                       dict(clock=[0, 7, 22]), dict(audio=[None, None])):
            with self.assertRaises(ValueError):
                heavy.summarize([dict(run(), **change)])

    def test_separate_qa_log(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "drive.json"
            file.write_text(json.dumps(dict(run(), diag=[])), "utf8")
            rows = ["99.9 setup", *run()["diag"], "121.1 after"]
            file.with_suffix(".playback").write_text("\n".join(rows), "utf8")
            self.assertEqual(heavy.read_run(file)["diag"], run()["diag"])

    def test_audio_track_change(self):
        item = run()
        item["audio"][1]["track"] += 1
        with self.assertRaises(ValueError):
            heavy.summarize([item])


if __name__ == "__main__":
    unittest.main()
