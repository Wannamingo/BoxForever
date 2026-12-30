"""Verify the paired audio log analyzer without an Android device."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hxs_audio as audio


STATE = "4156003B.5/slot5.hxs"


def fixture():
    prefix = "1.0 10 20 I "
    lines = [f"hakuX-native-state: load /app/states/{STATE}: done in 333 ms "
             "(made by 3.3.0-FEX-P0-QA unknown, guest time 42.0 s)",
             "APU reserve at 1x: title=4156003b low=6144 high=10240 prime=16384 bytes burst=960 frames"]
    for sec in range(12):
        count = int(sec >= 1) + int(sec >= 5)
        frames = max(0, sec - 1) * 30
        lines.append(f"playback: ns={sec * 1000000000} guest={frames} queued={frames} "
                     f"short={count} missing={count * 256}")
        lines.append(f"frames=1499 util=0.15 fifo={4096 if sec else 0}-9216 short=0 cb=94")
    return "\n".join(prefix + s for s in lines)


class RestoreAudioTest(unittest.TestCase):
    def test_startup_is_distinct_from_steady_playback(self):
        r = audio.analyze(fixture(), STATE, 8)
        self.assertEqual((r["short"], r["missing"], r["steady_missing"]), (2, 512, 256))
        self.assertEqual((r["burst"], r["fifo_min_frames"]), (960, 1024))
        s = audio.summarize([r, r])
        self.assertEqual((s["affected"], s["guest_fps"], s["missing_frames"]), (2, 30, 1024))

    def test_three_resumes_keep_one_stream(self):
        lines = [fixture().splitlines()[0]]
        for i in range(4):
            if i:
                lines.append("1.0 10 20 D AAudioStream_requestPause(s#1) called")
            lines.append("1.0 10 20 D AAudioStream_requestStart(s#1) called")
            for n in (100 * i, 100 * i + 80):
                lines.append(f"1.0 10 20 I playback: ns={n} guest={n} queued={n} short=0 missing=0")
        log = "\n".join(lines)
        self.assertEqual(audio.verify_focus(log, STATE), [80, 180, 280, 380])
        for bad in (log.replace("s#1", "s#2", 1), log.replace("short=0", "short=1", 1),
                    log.replace("1.0 10", "1.0 12", 1), log.replace("guest=380", "guest=300"),
                    log + "\n" + lines[0], "\n".join(lines[:-4])):
            with self.assertRaises(ValueError):
                audio.verify_focus(bad, STATE)

    def test_old_log_has_no_burst_field(self):
        r = audio.analyze(fixture().replace(" burst=960 frames", ""), STATE, 8)
        self.assertEqual(r["burst"], 0)

    def test_reject_incomplete_or_unrelated_logs(self):
        log = fixture()
        for bad in (log.replace(STATE, "4156003B.5/slot3.hxs"), log + "\nFatal signal 6",
                    log + "\noutput stream lost", log.replace("1.0 10 20 I playback", "1.0 11 20 I playback"),
                    log.replace("ns=4000000000", "ns=6000000000"), log.replace("missing=512", "missing=0"),
                    log.replace("util=0.15", "no stats"), log + "\n" + log):
            with self.assertRaises(ValueError):
                audio.analyze(bad, STATE, 8)
        with self.assertRaises(ValueError):
            audio.analyze(log, STATE, 85)


if __name__ == "__main__":
    unittest.main()
