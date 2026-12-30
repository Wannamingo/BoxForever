"""Recheck NFS MW slot 6 runs. Keep renderer, guest and Android clocks separate."""
import argparse
import json
import math
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_bench as bench

PLAYBACK = re.compile(r"playback: ns=(\d+) guest=(\d+) queued=(\d+) short=(\d+) missing=(\d+)")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read_run(path):
    sample = json.loads(path.read_text("utf8"))
    # Older captures exported QA lines separately from the Vulkan log.
    sidecar = path.with_suffix(".playback")
    if sidecar.exists() and not sample["diag"]:
        sample["diag"] = [s for s in sidecar.read_text("utf8").splitlines()
                          if sample["t0"] <= float(s.split()[0]) <= sample["t1"]]
    return sample


def playback(sample):
    """Use complete intervals. Audio totals include startup and must be differenced."""
    rows = []
    for line in sample["diag"]:
        match = PLAYBACK.search(line)
        require(match and sample["t0"] <= float(line.split()[0]) <= sample["t1"], "invalid QA line")
        require(str(sample["pid"]) == line.split()[1], "mixed processes")
        rows.append(tuple(map(int, match.groups())))
    require(len(rows) >= 2, "no complete interval")
    for a, b in zip(rows, rows[1:]):
        require(1_000_000_000 <= b[0] - a[0] < 2_000_000_000 and all(x <= y for x, y in zip(a, b)),
                "gap or reset in playback counters")
    require(rows[-1][0] - rows[0][0] >= 15_000_000_000, "short diagnostic")
    return [tuple(y - x for x, y in zip(a, b)) for a, b in zip(rows, rows[1:])]


def summarize(runs):
    require(runs and len({r["fg"] for r in runs}) == 1, "mixed modes")
    result = bench.summarize(runs)
    require(all(bool(bench.COUNTERS.search("\n".join(r["counters"]))) == r["fg"] for r in runs),
            "ZeroFG state mismatch")
    gaps, underruns = [], 0
    for r in runs:
        require(r["slot"] == 6 and not r["pilot"] and r["gas_ms"] == 23500, "wrong drive")
        require(len(r["clock"]) == 2 and r["clock"][0] == 0 and 22 <= r["clock"][1] < 25,
                "unexpected capture schedule")
        require(r["speeds"][0] == 0 and r["speeds"][1] >= 25, "missing motion")
        require(19 <= (r["stamps"][-1] - r["stamps"][0]) / 1e9 < 21, "incomplete drive")
        start, end = r["audio"]
        require(start and end and start["track"] == end["track"] and start["rate"] == end["rate"] == 48000
                and start["underruns"] <= end["underruns"], "missing or changed audio track")
        underruns += end["underruns"] - start["underruns"]
        gaps.extend(bench.intervals(r))
    result.update(worst_ms=round(max(gaps), 3), over100=sum(t > 100 for t in gaps),
                  over90=sum(t > 90 for t in gaps), system_underruns=underruns)
    if any(r["diag"] for r in runs):
        periods = [p for r in runs for p in playback(r)]
        ns, guest, queued, short, missing = map(sum, zip(*periods))
        rates = sorted(n * 1e9 / delta for delta, n, *_ in periods)
        result.update(seconds_qa=round(ns / 1e9, 3), guest_fps=round(guest * 1e9 / ns, 3),
                      queued_original=round(queued * 1e9 / ns, 3), guest_p10=round(rates[math.ceil(.1*len(rates))-1], 3),
                      windows_qa=len(periods), below20=sum(rate < 20 for rate in rates),
                      short_callbacks=short, missing_frames=missing, silence_ms=round(missing / 48, 3))
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", nargs="+", type=Path)
    args = parser.parse_args()
    print(json.dumps(summarize([read_run(f) for f in args.files]), indent=2))
