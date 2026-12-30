"""Summarize one continuous Rotate race and its per-minute pacing from saved QA readings."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_bench as bench


def analyze(sample):
    stats = bench.summarize([sample])
    gaps = bench.intervals(sample)
    stats.update(worst_ms=round(max(gaps), 3), over100=sum(t > 100 for t in gaps),
                 over250=sum(t > 250 for t in gaps), frames=len(gaps) + 1,
                 continuous=sample["continuous"], failures=sample["failures"])
    readings = sample["readings"]
    if not readings or any(a["t"] >= b["t"] for a, b in zip(readings, readings[1:])):
        raise ValueError("missing or disordered race readings")
    stats["actions"] = dict(Counter(r["action"] for r in readings))
    stats["readings"] = len(readings)
    stats["moving"] = sum(0 < r["speed"] <= 250 for r in readings)
    stats["unknown"] = sum(not 0 <= r["speed"] <= 250 for r in readings)
    stats["temp"] = sample["temp"]
    stats["peak_temp"] = max(*sample["temp"], *(t for _, t in sample["thermal"]))
    stats["errors"] = [s for s in sample["counters"] if re.search(
        r"fatal exception|fatal signal|VK_ERROR|interpolation failed|device lost|Vulkan error", s, re.I)]
    # Each log window is about one second. These are counts, not a stopwatch.
    windows = bench.COUNTERS.findall("\n".join(sample["counters"]))
    stats["below25"] = sum(float(real) < 25 for real, _, _, _ in windows)
    stats["zero_mid"] = sum(float(mid) == 0 for _, mid, _, _ in windows)
    longest = streak = 0
    for real, _, _, _ in windows:
        streak = streak + 1 if float(real) < 25 else 0
        longest = max(longest, streak)
    stats["longest_below25"] = longest
    stats["long_gaps"] = [dict(t=round((sample["stamps"][i] - sample["stamps"][0])/1e9, 3),
                               gap_ms=round(gap, 3)) for i, gap in enumerate(gaps) if gap > 100]
    periods = []
    times = sample["stamps"]
    for start in range(0, int(stats["seconds"]), 60):
        # Use full minutes only. The final partial minute is in the total.
        if start + 60 > stats["seconds"]:
            break
        subset = [t for t in times if start*1e9 <= t - times[0] < (start+60)*1e9]
        windows = [s for s in sample["counters"]
                   if start <= float(s.split()[0]) - sample["t0"] < start+60]
        row = bench.summarize([dict(layer=sample["layer"], sha=sample["sha"],
                                    stamps=subset, counters=windows)])
        feet = [r for r in readings if start <= r["t"] < start+60]
        periods.append(dict(minute=1+start//60, fps=row["fps"], p99_ms=row["p99_ms"],
                            real=row.get("real"), mid=row.get("mid"), windows=row["windows"],
                            moving=sum(0 < r["speed"] <= 250 for r in feet), samples=len(feet)))
    stats["minutes"] = periods
    return stats


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sample", type=Path)
    args = parser.parse_args()
    result = analyze(json.loads(args.sample.read_text("utf8")))
    print(json.dumps(result, indent=2))
    sys.exit(1 if result["errors"] or result["failures"] or not result["continuous"] else 0)
