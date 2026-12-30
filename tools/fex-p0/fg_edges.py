"""Compare simultaneous ZeroFG outputs in a diagnostic Rotate .pairs stream."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_quality as q

RECORD = q.HEADER.size + 4 * q.BYTES
TAGS = ("prev", "before", "after", "next")


def excursion(a, m, c):
    """Distance beyond the per-channel temporal interval. Count pixels, not channels."""
    over12 = over24 = 0
    for i in range(0, len(a), 3):
        if m[i:i + 3] == c[i:i + 3]:
            continue
        d = 0
        for j in range(i, i + 3):
            lo, hi = (a[j], c[j]) if a[j] < c[j] else (c[j], a[j])
            d = max(d, lo - m[j], m[j] - hi)
        over12 += d > 12
        over24 += d > 24
    return dict(over12=over12, over24=over24)


def inspect(raw, w=q.WIDTH, h=q.HEIGHT):
    # The diagnostic shader stores the unrefined estimate in the fourth plane.
    size = 4 * w * h
    start = q.HEADER.size
    if len(raw) != start + 4 * size:
        raise ValueError("incomplete paired record")
    if any(word >> 30 != 3 for word, in struct.iter_unpack("<I", raw[-size:])):
        raise ValueError("invalid RGB10A2 reference plane")
    after, (a, new, c) = q.inspect(raw[:-size], w, h)
    before, (_, old, _) = q.inspect(raw[:start + size] + raw[-size:] + raw[-2 * size:-size], w, h)
    row = {k: after[k] for k in ("seq", "fallback", "changed", "stable")}
    for name, stats, pixels in (("before", before, old), ("after", after, new)):
        row[name] = dict(drift=stats["drift"], distinct=stats["distinct"],
                         copy=int(stats["current_matches"] == w * h),
                         gradient=stats["gradient"][1], **excursion(a, pixels, c))
    return row, (a, old, new, c)


def summarize(rows):
    if not rows or any(a["seq"] >= b["seq"] for a, b in zip(rows, rows[1:])):
        raise ValueError("expected an increasing frame sequence")
    usable = [r for r in rows if not r["fallback"]]
    result = dict(count=len(rows), fallback=len(rows) - len(usable))
    for k in ("changed", "stable"):
        result[k] = sum(r[k] for r in usable)
    for name in ("before", "after"):
        totals = {k: sum(r[name][k] for r in usable) for k in rows[0][name]}
        totals["bad_fallbacks"] = sum(r["fallback"] and not r[name]["copy"] for r in rows)
        result[name] = totals
    return result


def analyze(path, output):
    if not path.stat().st_size or path.stat().st_size % RECORD:
        raise ValueError("invalid stream length")
    output.mkdir(parents=True, exist_ok=False)
    digest = hashlib.sha256()
    rows = []
    with path.open("rb") as stream:
        while raw := stream.read(RECORD):
            digest.update(raw)
            row, samples = inspect(raw)
            row["index"] = len(rows)
            for tag, rgb in zip(TAGS, samples):
                q.png(output / f"{len(rows):02d}-{tag}.png", rgb, q.WIDTH, q.HEIGHT)
            rows.append(row)
    summary = dict(sha256=digest.hexdigest(), **summarize(rows))
    (output / "edges.json").write_text(json.dumps(dict(summary=summary, frames=rows), indent=2), "utf8")
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stream", type=Path)
    parser.add_argument("new_folder", type=Path)
    args = parser.parse_args()
    stats = analyze(args.stream, args.new_folder)
    print(json.dumps(stats))
    sys.exit(1 if any(stats[k]["bad_fallbacks"] or stats[k]["drift"] for k in ("before", "after")) else 0)
