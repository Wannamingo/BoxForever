"""Analyse repeated NFS MW drives on RG Rotate, including complete 20–27 fps windows."""
import argparse
import json
from pathlib import Path
import re
import statistics
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_bench as bench


def complete_windows(sample):
    """Skip the first partial interval in each trace. Legacy APKs have no slow counter."""
    previous = None
    for line in sample["counters"]:
        match = bench.COUNTERS.search(line)
        if not match:
            continue
        stamp = float(line.split()[0])
        if not sample["t0"] <= stamp <= sample["t1"] or previous is not None and stamp <= previous:
            raise ValueError("out-of-order counters or wrong interval")
        start, previous = previous, stamp
        if start is None or stamp - start > 1.25:
            continue
        asynchronous = int(re.search(r"\basync=(\d+)", line)[1])
        slow = re.search(r"\bslow=(\d+)", line)
        if slow and int(slow[1]) > asynchronous:
            raise ValueError("inconsistent slow counter")
        yield (float(match[1]), float(match[2]), int(match[4]), asynchronous,
               int(slow[1]) if slow else None)


def aggregate(rows):
    if not rows:
        return {"windows": 0}
    real, mid, fallback, generated, slow = zip(*rows)
    if any(n is None for n in slow) and not all(n is None for n in slow):
        raise ValueError("mixed counter formats")
    return dict(windows=len(rows), real=round(statistics.mean(real), 3),
                mid=round(statistics.mean(mid), 3), fallback=sum(fallback),
                generated=sum(generated), slow=None if slow[0] is None else sum(slow))


def section_fps(series, begin, end):
    """Count presentations in fixed, half-open time ranges after the initial stamp."""
    count = 0
    for s in series:
        start = s["stamps"][0]
        if s["stamps"][-1] - start < end * 10**9:
            raise ValueError("short trace")
        count += sum(begin * 10**9 < t - start <= end * 10**9 for t in s["stamps"])
    return round(count / ((end - begin) * len(series)), 3)


def report(series):
    if not series or len({(s["slot"], s["gas_ms"], s["fg"]) for s in series}) != 1:
        raise ValueError("use one state, acceleration and mode per series")
    pooled = bench.summarize(series)
    windows = []
    for sample in series:
        rows = list(complete_windows(sample))
        if bool(rows) != sample["fg"] or (not sample["fg"] and pooled["windows"]):
            raise ValueError("unexpected ZeroFG mode or insufficient telemetry")
        windows.extend(rows)
    pooled["complete"] = aggregate(windows)
    pooled["target"] = aggregate([r for r in windows if 20 <= r[0] <= 27])
    pooled["first6"] = section_fps(series, 0, 6)
    pooled["remaining14"] = section_fps(series, 6, 20)
    pooled["run_fps"] = [bench.summarize([sample])["fps"] for sample in series]
    pooled["over42_pct"] = round(100 * pooled["over42"] / sum(len(bench.intervals(s)) for s in series), 3)
    return pooled


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("traces", type=Path, nargs="+")
    args = parser.parse_args()
    print(json.dumps(report([json.loads(p.read_text(encoding="utf-8")) for p in args.traces]), indent=2))


if __name__ == "__main__":
    main()
