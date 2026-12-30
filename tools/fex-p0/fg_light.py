"""Replay the RG Rotate lighting exception on local paired NFS captures."""
import argparse
import json
import re
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_camera as camera
import fg_tunnel
import fg_edges as edges


def exposure(changed, stable, severe, matches, neutral, unexplained):
    return (30 <= changed <= 80 and stable >= 120 and severe <= 8
            and 3 * matches >= changed and 3 * neutral >= changed and unexplained <= 20)


def classify(a, b, profile=True):
    counts = camera.classify(a, b)
    if not profile or not counts["new"]:
        return counts["new"], False
    neutral = unexplained = 0
    for p in camera.GRID:
        if camera.distance(a, p, b, p) < camera.UNORM[22]:
            continue
        d = [b[p + j] - a[p + j] for j in range(3)]
        if max(map(abs, d)) <= 90 and max(d) - min(d) <= 20:
            neutral += 1
        elif not any(camera.distance(a, p + off, b, p) <= camera.UNORM[16] for off in camera.OFFSETS):
            unexplained += 1
    relit = exposure(counts["changed"], counts["stable"], counts["severe"],
                     counts["matches"], neutral, unexplained)
    return not relit, relit


def replay(path):
    if not path.stat().st_size or path.stat().st_size % edges.RECORD:
        raise ValueError("incomplete diagnostic stream")
    previous = -1
    result = []
    with path.open("rb") as stream:
        while raw := stream.read(edges.RECORD):
            seq, gpu = camera.q.HEADER.unpack_from(raw)
            if seq <= previous or gpu not in (0, 1):
                raise ValueError("unexpected frame header")
            previous = seq
            data = memoryview(raw)[camera.q.HEADER.size:]
            n = camera.q.BYTES
            a, b = data[:n], data[2*n:3*n]
            old, _ = classify(a, b, False)
            new, relit = classify(a, b)
            result.append(dict(seq=seq, gpu=gpu, old=old, new=new, relit=relit))
    return result


def drives(series, times):
    """Match the two HUD readings to each monotonic capture, in the same order."""
    if len(series) != len(times) or not series:
        raise ValueError("one game clock range per drive required")
    result = fg_tunnel.report(series)
    real_seconds = game_seconds = 0.0
    speeds = []
    relit = 0
    for s, (start, end) in zip(series, times):
        clock = s["clock"]
        if (len(clock) != 6 or clock[0] != 0 or any(a >= b for a, b in zip(clock, clock[1:]))
                or not 20 <= clock[-1] <= 24 or not 0 <= start < end <= start + 25):
            raise ValueError("invalid capture time or HUD readings")
        real_seconds += clock[-1]
        game_seconds += end - start
        speeds.append(round(100 * (end - start) / clock[-1], 2))
        relit += sum(int(n) for n in re.findall(r"\brelit=(\d+)", "\n".join(s["counters"])))
    result.update(speed_pct=round(100 * game_seconds / real_seconds, 2),
                  speeds=speeds, elapsed=round(real_seconds, 4), game=round(game_seconds, 2))
    if result["windows"]:
        generated = result["async_presents"]
        result["relit"] = relit
        result["repeat_pct"] = round(100 * result["fallback"] / generated, 2) if generated else None
        result["net_estimate"] = round(result["mid"] * (1 - result["fallback"] / generated), 3) if generated else None
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", type=Path, nargs="+")
    parser.add_argument("--hud", type=float, nargs=2, action="append", metavar=("START", "END"),
                        help="Race clock in seconds from the first and last screenshot for each JSON")
    args = parser.parse_args()
    if args.hud:
        print(json.dumps(drives([json.loads(p.read_text(encoding="utf-8")) for p in args.paths],
                                args.hud), indent=2))
    elif len(args.paths) == 1:
        frames = replay(args.paths[0])
        print(json.dumps(dict(old=sum(r["old"] for r in frames), new=sum(r["new"] for r in frames),
                              mismatches=sum(r["old"] != r["gpu"] for r in frames),
                              relit=[r["seq"] for r in frames if r["relit"]]), indent=2))
    else:
        parser.error("pass one .pairs file or a list of drive JSON traces with --hud")
