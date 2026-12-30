"""SurfaceFlinger and ZeroFG measurements for an isolated RG Rotate QA install."""
import argparse
import json
import math
from pathlib import Path
import re
import shlex
import statistics
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify as v

ROOT = v.OUTPUT / "zerofg-rotate"
COUNTERS = re.compile(r"queued: real=([\d.]+) midpoints=([\d.]+) total=([\d.]+) fps, scene-fallbacks=(\d+)")


def intervals(data):
    stamps = data["stamps"]
    v.require(len(stamps) > 60 and "SurfaceView" in data["layer"] and v.FULL_PKG in data["layer"],
              "unexpected sample or layer")
    gaps = [(b - a) / 1e6 for a, b in zip(stamps, stamps[1:])]
    v.require(min(gaps) > 0, "invalid frame order")
    return gaps


def summarize(series):
    """Pool frame intervals. Never take differences across capture boundaries."""
    hashes = {s["sha"] for s in series}
    v.require(len(hashes) == 1, "mixed packages")
    gaps = sorted(gap for s in series for gap in intervals(s))
    windows = [COUNTERS.findall("\n".join(s["counters"])) for s in series]
    v.require(all(windows) or not any(windows), "mixed runs with and without ZeroFG counters")
    times = sorted((s["t0"], s["t1"]) for s in series if "t0" in s and "t1" in s)
    v.require(all(start < end for start, end in times)
              and all(a[1] <= b[0] for a, b in zip(times, times[1:])), "invalid or overlapping runs")
    rows = [r for window in windows for r in window]
    result = dict(sha=hashes.pop(), runs=len(series), seconds=round(sum(gaps) / 1000, 3),
                  fps=round(1000 / statistics.mean(gaps), 3),
                  over42=sum(gap > 42 for gap in gaps), windows=len(rows))
    for p in (50, 95, 99):
        result[f"p{p}_ms"] = round(gaps[math.ceil(p / 100 * len(gaps)) - 1], 3)
    if rows:
        result.update({k: round(statistics.mean(map(float, col)), 3)
                       for k, col in zip(("real", "mid", "queued"), zip(*rows))})
        result["fallback"] = sum(int(r[3]) for r in rows)
    gpu = [(float(m), int(n)) for s in series for m, n in
           re.findall(r"gpu-us=([\d.]+) samples=(\d+)", "\n".join(s["counters"]))]
    samples = sum(n for _, n in gpu)
    if samples:
        result["gpu_samples"] = samples
        result["gpu_ms"] = round(sum(us * n for us, n in gpu) / samples / 1000, 3)
    asynchronous = [int(x) for s in series for x in re.findall(r"\basync=(\d+)", "\n".join(s["counters"]))]
    if asynchronous:
        result["async_presents"] = sum(asynchronous)
    # Keep only complete reporting periods. Driver counters are per second,
    # and their first ten-second window can include setup or a previous mode.
    waits = [row for s in series for row in queue_windows(s)]
    if waits:
        result["queue_windows"] = len(waits)
        result["queue_ms_per_s"] = {k: round(statistics.mean(col), 2)
                                    for k, col in zip(("lock", "submit", "present", "wait", "acquire"), zip(*waits))}
    return result


QUEUE = re.compile(r"queue's lock waited for ([\d.]+) ms/s; the presenter's submits held it ([\d.]+) ms/s,"
                   r" its presents ([\d.]+); it waited ([\d.]+) ms/s for its passes \(.*?\), ([\d.]+) for images")


def queue_windows(data):
    start = data.get("t0")
    previous = None
    if start is None:
        return
    for line in data["counters"]:
        match = QUEUE.search(line)
        if not match:
            continue
        stamp = float(line.split()[0])
        if previous is not None and start <= previous < stamp <= data["t1"] and stamp - previous <= 10.25:
            yield tuple(map(float, match.groups()))
        previous = stamp


def shell(cmd):
    return v.adb("shell", cmd)


def capture(seconds):
    v.require_rotate()
    pkg = v.FULL_PKG
    path = shell("pm path " + pkg).removeprefix("package:")
    v.require(path.startswith("/data/app/") and path.endswith("/base.apk") and pkg in path, "unknown package")
    sha = shell("sha256sum " + path).split()[0]

    def process():
        v.require(pkg in shell("dumpsys window | grep mCurrentFocus"), "QA must be in the foreground")
        pid = shell("pidof " + pkg + ":native")
        v.require(pid.isdecimal(), "expected one native process")
        return pid

    def temperature():
        return int(shell("dumpsys battery | grep temperature").split()[-1]) / 10

    def ring(name):
        dump = shell("dumpsys SurfaceFlinger --latency " + shlex.quote(name))
        return sorted({int(f[1]) for row in dump.splitlines() if len(f := row.split()) == 3 and 0 < int(f[1]) < 2**62})

    pid = process()
    temp = temperature()
    for layer in shell("dumpsys SurfaceFlinger --list | grep -F " + pkg).splitlines():
        if "SurfaceView" in layer and pkg in layer and "Background" not in layer:
            initial = ring(layer)
            if len(initial) > 20:
                break
    else:
        raise RuntimeError("no active QA SurfaceView")
    stamps = [initial[-1]]
    start = float(shell("date +%s.%N"))
    deadline = time.monotonic() + seconds + 5
    while stamps[-1] - stamps[0] < seconds * 1e9:
        time.sleep(0.71)
        rows = ring(layer)
        v.require(rows and rows[0] <= stamps[-1] and time.monotonic() < deadline, "lost or stalled frame history")
        stamps.extend(t for t in rows if t > stamps[-1])
    end = float(shell("date +%s.%N"))
    v.require(process() == pid, "native process changed")
    lines = v.adb("logcat", "--pid=" + pid, "-v", "epoch", "-d", "-t", "12000").splitlines()
    counters = [line for line in lines if ("BoxForever-ZeroFG:" in line or "hakuX-hle-back: present: the queue's lock" in line)
                and start <= float(line.split()[0]) <= end]
    return dict(sha=sha, pid=pid, t0=start, t1=end, layer=layer, stamps=stamps, temp=[temp, temperature()],
                counters=counters)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("labels", nargs="+")
    parser.add_argument("--seconds", type=int, help="Record a fresh sample on Rotate for a single new label")
    args = parser.parse_args()
    v.require(all(re.fullmatch(r"[a-zA-Z0-9_-]{1,48}", name) for name in args.labels), "invalid label")
    v.require(len(args.labels) == len(set(args.labels)), "duplicate label")
    paths = [ROOT / (label + ".json") for label in args.labels]
    if args.seconds is not None:
        v.require(len(paths) == 1 and not paths[0].exists() and 10 <= args.seconds <= 60, "use a new label and 10–60 s")
        ROOT.mkdir(parents=True, exist_ok=True)
        data = capture(args.seconds)
        intervals(data)
        with paths[0].open("x", encoding="utf-8") as f:
            json.dump(data, f, indent=2)
    series = [json.loads(p.read_text(encoding="utf-8")) for p in paths]
    print(json.dumps(summarize(series), indent=2))


if __name__ == "__main__":
    main()
