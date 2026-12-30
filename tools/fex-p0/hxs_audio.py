"""Summarize paired HXS audio runs, including gaps during startup."""
import argparse
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fg_heavy import PLAYBACK, require
from burnout_audio import APU, ERROR

RESTORE = re.compile(r"hakuX-native-state: load .*?/states/(\w+\.\d+/slot\d+\.hxs): done in (\d+) ms "
                     r"\(made by ([^,]+), guest time ([\d.]+) s\)")
LIMITS = re.compile(r"APU reserve at 1x: title=(\w+) low=(\d+) high=(\d+) prime=(\d+) bytes"
                    r"(?: burst=(\d+) frames)?")


def analyze(log, state, seconds):
    require(not ERROR.search(log) and not re.search("Fatal signal|FATAL EXCEPTION", log), "runtime failure")
    loads = RESTORE.findall(log)
    require(len(loads) == 1 and loads[0][0] == state, "expected exactly one matching restore")
    _, ms, version, clock = loads[0]
    limits = LIMITS.findall(log)
    require(limits and limits[-1][0].lower() == state[:8].lower(), "missing APU limits")
    _, low, high, prime, burst = limits[-1]
    diag = [line for line in log.splitlines() if PLAYBACK.search(line) or APU.search(line)]
    require(len({line.split()[1] for line in diag}) == 1, "missing or mixed process counters")
    rows = [tuple(map(int, x)) for x in PLAYBACK.findall(log)]
    require(len(rows) >= 2 and rows[0][3:] == (0, 0), "need initial gap counters")
    for a, b in zip(rows, rows[1:]):
        require(all(y >= x for x, y in zip(a, b)) and b[0] > a[0], "counter reset")
    # Keep startup losses. Exclude loading and the first partial second from FPS.
    active = [r for r in rows if r[1] and r[2]]
    require(active and all(0.9e9 <= b[0] - a[0] < 2e9 for a, b in zip(active, active[1:])),
            "incomplete playback log")
    elapsed = (active[-1][0] - active[0][0]) / 1e9
    require(elapsed >= seconds, "insufficient gameplay")
    packets = [tuple(map(int, vals)) for vals in APU.findall(log) if int(vals[4])]
    require(len(packets) >= max(2, seconds), "missing FIFO history")
    # Skip the initial fill, which always samples an empty ring.
    fifo_min = min(p[1] for p in packets[1:]) // 4
    return dict(state=state, version=version, guest_time=clock, load_ms=int(ms), burst=int(burst or 0),
                low=int(low), high=int(high), prime=int(prime), fifo_min_frames=fifo_min,
                seconds=elapsed, frames=active[-1][1] - active[0][1], short=rows[-1][3],
                missing=rows[-1][4], steady_missing=active[-1][4] - active[0][4])


def verify_focus(log, state):
    """Check a single process across three Home / launcher round trips."""
    require(not ERROR.search(log) and not re.search("Fatal signal|FATAL EXCEPTION", log), "runtime failure")
    loads = RESTORE.findall(log)
    require(len(loads) == 1 and loads[0][0] == state, "unexpected restore on resume")
    events = []
    windows = []
    last = None
    ids = set()
    for line in log.splitlines():
        event = re.search(r"AAudioStream_request(Start|Pause)\(s#(\d+)\) called", line)
        playback = PLAYBACK.search(line)
        if not (event or playback or RESTORE.search(line)):
            continue
        ids.add(line.split()[1])
        if event:
            events.append(event.groups())
            if event[1] == "Start":
                windows.append([])
        if playback:
            row = tuple(map(int, playback.groups()))
            require(row[3:] == (0, 0), "PCM starvation")
            if last:
                require(row[0] > last[0] and row[1] >= last[1] and row[2] >= last[2], "counter reset")
            last = row
            if events and events[-1][0] == "Start":
                windows[-1].append(row)
    require(len(ids) == 1 and len({stream for _, stream in events}) == 1, "process or stream changed")
    require([e for e, _ in events] == ["Start"] + ["Pause", "Start"] * 3, "incomplete focus log")
    for w in windows:
        require(w and min(w[-1][i] - w[0][i] for i in (1, 2)) >= 60, "game did not resume")
    return [w[-1][1] for w in windows]


def summarize(items):
    seconds = sum(r["seconds"] for r in items)
    missing = sum(r["missing"] for r in items)
    return dict(runs=len(items), affected=sum(r["missing"] > 0 for r in items),
                short=sum(r["short"] for r in items), missing_frames=missing,
                missing_ms=round(missing / 48, 3), seconds=round(seconds, 3),
                guest_fps=round(sum(r["frames"] for r in items) / seconds, 2),
                min_fifo_frames=min(r["fifo_min_frames"] for r in items))


def compare(root, candidate):
    groups = {}
    for group, state, trials, length in [
            ("madagascar", "4156003B.5/slot5.hxs", ["1", "2", "3", "4", "5"], 8),
            ("burnout", "4541005B.1/slot3.hxs", ["burn1", "burn2"], 8),
            ("madagascar_long", "4156003B.5/slot5.hxs", ["long"], 85)]:
        runs = {}
        for prefix in ("before", candidate):
            runs[prefix] = [analyze((root / f"{prefix}-{n}.log").read_text("utf-8"), state, length)
                            for n in trials]
        for field in ("version", "guest_time", "prime"):
            require(len({r[field] for series in runs.values() for r in series}) == 1, "different " + field)
        groups[group] = {k: summarize(v) for k, v in runs.items()}
        groups[group]["runs"] = runs
    return groups


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("--candidate", default="audioA")
    parser.add_argument("--focus", action="store_true", help="also check normalFocus.log")
    args = parser.parse_args()
    if args.focus:
        print("focus guest frames", verify_focus((args.folder / "normalFocus.log").read_text("utf-8"),
                                                  "4156003B.5/slot5.hxs"))
    result = compare(args.folder, args.candidate)
    for key, group in result.items():
        print(key, group["before"], group[args.candidate])
    (args.folder / "comparison.json").write_text(json.dumps(result, indent=2) + "\n", "utf-8")
