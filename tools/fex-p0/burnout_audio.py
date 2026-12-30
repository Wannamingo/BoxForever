"""Validate Burnout 3 race audio from isolated full QA on RG Rotate."""
import argparse
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_adaptive as adaptive
import fg_bench as bench
from fg_heavy import PLAYBACK, playback, require

APU = re.compile(r"frames=(\d+) util=[\d.-]+ fifo=(\d+)-(\d+) short=(\d+) cb=(\d+)")
ERROR = re.compile(r"output stream lost|output stream: start failed|no output stream|host fault:", re.I)


def audio_track(run):
    tracks = run["audio"]
    require(len(tracks) >= 2 and all(t and t["rate"] == 48000 for t in tracks), "missing 48 kHz track")
    require(len({t["track"] for t in tracks}) == 1, "audio track changed")
    for t in tracks:
        fields = t["row"].split()
        require(fields[1] == "yes" and fields[2] == str(run["pid"]) and
                int(fields[0]) == t["track"] and int(fields[9]) == t["rate"] and
                int(fields[21]) == t["underruns"], "wrong AudioFlinger row")
    counts = [t["underruns"] for t in tracks]
    require(counts == sorted(counts), "AudioFlinger reset")
    return counts[-1] - counts[0]


def check_log(path, run):
    log = path.with_suffix(".log").read_text(encoding="utf-8", errors="replace")
    require(not adaptive.FAULT.search(log) and not ERROR.search(log), "runtime or audio failure")
    lines = [line for line in log.splitlines() if PLAYBACK.search(line)]
    require(lines and all(line.split()[1] == str(run["pid"]) for line in lines), "mixed QA log")
    # Keep launch, driving and any tail separate. Check every diagnostic sample
    # rather than inferring no dropouts from a final AudioFlinger snapshot.
    window = [line for line in lines if run["t0"] <= float(line.split()[0]) <= run["t1"]]
    require(window == run["diag"] and window, "playback log mismatch")
    first = tuple(map(int, PLAYBACK.search(window[0]).groups()))
    end = tuple(map(int, PLAYBACK.search(lines[-1]).groups()))
    return dict(pre_short=first[3], pre_missing=first[4], total_short=end[3], total_missing=end[4])


def matched(paths):
    result = adaptive.series(paths, True)
    runs = [json.loads(p.read_text(encoding="utf-8")) for p in paths]
    require(result["scenario"] == "Race", "not a Burnout race")
    before = [check_log(p, r) for p, r in zip(paths, runs)]
    result.update({k: sum(x[k] for x in before) for k in before[0]})
    result["underruns"] = sum(audio_track(r) for r in runs)
    result["missing_ms"] = round(result["missing_frames"] / 48, 3)
    return result


def continuous(path):
    r = json.loads(path.read_text(encoding="utf-8"))
    duration = r["t1"] - r["t0"]
    require(600 <= duration <= 900 and not r["holes"], "duration or missing SurfaceFlinger history")
    require(r["device_clock"] and r["game"] == "4541005b" and r["slot"] == 2 and r["scenario"] == "Race",
            "expected slot 2 race")
    meta = "\n".join(r["meta"])
    for marker in ("4541005B.1/slot2.hxs: done in", 'device "Mali-G52"', "APU reserve at 1x:",
                   "640x480 into 720x540: bilinear", "NV2A surface barriers: consumer stages on Mali-G52"):
        require(marker in meta, "missing " + marker)
    require(all(line.split()[1] == str(r["pid"]) for line in r["meta"] + r["apu"] + r["counters"]),
            "mixed processes")
    require(r["pedals"][0] < r["t0"] * 1000 and r["pedals"][-1] >= (r["t1"] - 6) * 1000 and
            all(0 < b - a <= 15000 for a, b in zip(r["pedals"], r["pedals"][1:])), "drive input missing")
    require(r["pics"] and r["pics"][0][1] <= 5 and r["pics"][-1][1] >= duration - 5 and
            all(0 < b[1] - a[1] <= 30 for a, b in zip(r["pics"], r["pics"][1:])), "missing captures")
    for index, _, _ in r["pics"]:
        require(path.with_name(f"{path.stem}-{index:02}.png").is_file(), "missing HUD capture")
    result = bench.summarize([r])
    require(abs(result["seconds"] - duration) < 1, "presentation duration mismatch")
    require(result["windows"] >= 0.9 * duration if r["fg"] else not r["counters"], "ZeroFG mode mismatch")
    ns, guest, queued, short, missing = map(sum, zip(*playback(r)))
    require(abs(ns / 1e9 - duration) < 3, "missing playback coverage")
    samples = [APU.search(line) for line in r["apu"]]
    require(len(samples) >= duration - 5 and all(samples), "missing APU statistics")
    frames, low, high, short_cb, callbacks = zip(*(map(int, m.groups()) for m in samples))
    require(90 < sum(callbacks) / duration < 97, "unexpected callback rate")
    result.update(check_log(path, r))
    result.update(enabled=r["fg"], pid=r["pid"], guest_fps=round(guest * 1e9 / ns, 3),
                  queued_original=round(queued * 1e9 / ns, 3), playback_s=round(ns / 1e9, 3),
                  short_callbacks=short, missing_frames=missing, missing_ms=round(missing / 48, 3),
                  callbacks=sum(callbacks), apu_short=sum(short_cb), underruns=audio_track(r),
                  worst_ms=round(max(bench.intervals(r)), 3), fifo_min_ms=round(min(low) / 192, 3),
                  fifo_max_ms=round(max(high) / 192, 3), captures=len(r["pics"]),
                  temp_max=max(p[2] for p in r["pics"]), apu_frames=sum(frames))
    return result


def report(before, after, long_runs):
    def group(paths):
        groups = {False: [], True: []}
        for path in paths:
            mode = json.loads(path.read_text(encoding="utf-8"))["fg"]
            groups[mode].append(path)
        require(all(groups.values()), "both ZeroFG modes required")
        return [matched(groups[mode]) for mode in (False, True)]

    left, right = group(before), group(after)
    long = sorted((continuous(path) for path in long_runs), key=lambda r: r["enabled"])
    require([r["enabled"] for r in long] == [False, True], "one continuous race in each mode")
    require(left[0]["sha"] == left[1]["sha"] and left[0]["sha"] != right[0]["sha"] and
            len({r["sha"] for r in right + long}) == 1, "incorrect APK pairing")
    require([r["runs"] for r in left] == [r["runs"] for r in right], "unbalanced groups")
    return dict(before=left, after=right, races=long)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("before", "after", "long"):
        parser.add_argument("--" + name, type=Path, nargs="+", required=True)
    args = parser.parse_args()
    print(json.dumps(report(args.before, args.after, args.long), indent=2))
