"""Small synthetic checks, independent of the Android SDK, Gradle and the device."""
from pathlib import Path
import json
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_bench
import rotate
import verify


class RotateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)

    def test_surface(self):
        path = self.folder / "latency.txt"
        layer = f"SurfaceView[{verify.FULL_PKG}]#0\n"
        # Include the refresh period, empty entries and pending fences.
        rows = "16666666\n0\t0\t0\n" + "".join(f"0\t{i * 20000000}\t1\n" for i in range(1, 110))
        rows += "0\t9223372036854775807\t0\n"
        path.write_text(layer + rows)
        self.assertEqual(rotate.latency(path), dict(frames=109, fps=50, median_ms=20, p95_ms=20))
        for bad in (layer + rows + "0\t20000000\t1\n", "SurfaceView[other]#0\n" + rows, layer + "0\t2\t1\n"):
            path.write_text(bad)
            with self.assertRaises(RuntimeError):
                rotate.latency(path)

    def test_fg_continuous_samples(self):
        a = dict(sha="a" * 64, layer=f"SurfaceView[{verify.FULL_PKG}]",
                 stamps=[i * 20000000 for i in range(1, 101)],
                 counters=["BoxForever-ZeroFG: queued: real=30.0 midpoints=20.0 total=50.0 fps, scene-fallbacks=1 gpu-us=7250 samples=20"])
        # The idle gap between two recordings must not affect the average or tail.
        b = dict(a, stamps=[t + 8000000000 for t in a["stamps"]])
        data = fg_bench.summarize([a, b])
        self.assertEqual((data["fps"], data["p99_ms"], data["over42"]), (50, 20, 0))
        self.assertEqual((data["windows"], data["mid"], data["fallback"]), (2, 20, 2))
        self.assertEqual((data["gpu_ms"], data["gpu_samples"]), (7.25, 40))
        with self.assertRaises(RuntimeError):
            fg_bench.summarize([a, dict(b, sha="b" * 64)])
        with self.assertRaises(RuntimeError):
            fg_bench.summarize([dict(a, stamps=a["stamps"] + [1])])

    def test_fg_run_boundaries(self):
        a = dict(sha="a" * 64, layer=f"SurfaceView[{verify.FULL_PKG}]",
                 stamps=[i * 20000000 for i in range(1, 101)], counters=[], t0=0, t1=2)
        b = dict(a, stamps=[t + 8000000000 for t in a["stamps"]], t0=8, t1=10)
        self.assertEqual(fg_bench.summarize([b, a])["windows"], 0)
        with self.assertRaisesRegex(RuntimeError, "overlapping"):
            fg_bench.summarize([a, dict(b, t0=1)])
        log = "queued: real=30.0 midpoints=1.0 total=31.0 fps, scene-fallbacks=0"
        with self.assertRaisesRegex(RuntimeError, "mixed runs"):
            fg_bench.summarize([a, dict(b, counters=[log])])

    def test_fg_sync(self):
        def message(t, wait):
            return (f"{t} I hakuX-hle-back: present: the queue's lock waited for 5.0 ms/s; "
                    f"the presenter's submits held it 6.0 ms/s, its presents 44.0; it waited {wait} ms/s "
                    "for its passes (host wait by default), 3.0 for images")

        a = dict(sha="a" * 64, layer=f"SurfaceView[{verify.FULL_PKG}]",
                 stamps=[i * 20000000 for i in range(1, 101)], t0=0, t1=35,
                 counters=[message(2, 900), message(12.1, 35), message(22.2, 65), message(34, 400),
                           "queued: real=30.0 midpoints=8.0 total=38.0 fps, scene-fallbacks=0 "
                           "gpu-us=8100 samples=8 async=8"])
        result = fg_bench.summarize([a])
        self.assertEqual((result["queue_windows"], result["async_presents"]), (2, 8))
        self.assertEqual(result["queue_ms_per_s"]["wait"], 50)
        self.assertEqual(result["queue_ms_per_s"]["present"], 44)

    def test_log_counters(self):
        log = ("BoxForever-ZeroFG: queued: real=30.0 midpoints=1.0 total=31.0 fps\n"
               "BoxForever-ZeroFG: queued: real=28.0 midpoints=2.0 total=30.0 fps\n")
        self.assertEqual(rotate.zero_fg(log), dict(windows=2, real=29, midpoints=1.5, total=30.5))
        with self.assertRaises(RuntimeError):
            rotate.zero_fg("Adaptive state=4")
        with self.assertRaises(RuntimeError):
            rotate.load_ms("Loading slot 11...")

    def test_import_must_change_preferences(self):
        export = {"exports": {"a": {"mode": ['"launch_mode": "resume"', '"ask_on_launch": true'],
                                    "sha256": "a" * 64}}}
        (self.folder / "resumeExport-mode.json").write_text(json.dumps(export))
        for mode in ("resume", "ask"):
            xml = (f'<string name="launch_mode">{mode}</string>'
                   '<boolean name="ask_on_launch" value="true" />')
            (self.folder / "resumeImport-mode.json").write_text(json.dumps(dict(export, prefs=xml)))
            if mode == "resume":
                self.assertEqual(rotate.settings(self.folder, "resume"), "a" * 64)
            else:
                with self.assertRaises(RuntimeError):
                    rotate.settings(self.folder, "resume")

    def test_hle_changes_invalidate_core(self):
        # Old metadata only includes the native subtree and the full Git tree.
        def git(command, *args):
            if command == "diff":
                self.assertIn("hw", args)
                return ""
            return {"index:external/fex": verify.FEX, "index:native": "same",
                    "old:hw": "before", "index:hw": "after"}[args[0]]

        meta = dict(tree="old", native_tree="same", source_sha256={})
        with patch.object(verify, "git", side_effect=git):
            with self.assertRaisesRegex(RuntimeError, "hw sources changed"):
                verify.verify_core_inputs(meta, "index")
            verify.verify_core_inputs(dict(meta, hw_tree="after"), "index")


if __name__ == "__main__":
    unittest.main()
