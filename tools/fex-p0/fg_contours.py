"""Evaluate motion at high-contrast contours in simultaneous RG Rotate GPU captures."""
import argparse
import hashlib
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_edges as edges


def score(a, old, new, c, w, h):
    """Thresholds are in RGB8. Select pixels using the two originals only."""
    if w < 1 or h < 1 or any(len(src) != 3 * w * h for src in (a, old, new, c)):
        raise ValueError("invalid RGB planes")
    result = {k: dict(out12=0, out24=0, mixed=0, distinct=0) for k in ("before", "after")}
    count = 0
    for p in range(0, len(a), 3):
        motion = max(abs(a[p] - c[p]), abs(a[p+1] - c[p+1]), abs(a[p+2] - c[p+2]))
        if motion < 48:
            continue
        x, y = p // 3 % w, p // (3 * w)
        neighbors = [p + off for ok, off in ((x, -3), (x+1 < w, 3), (y, -w*3), (y+1 < h, w*3)) if ok]
        if not any(abs(src[p+j] - src[q+j]) >= 40 for src in (a, c) for q in neighbors for j in range(3)):
            continue
        count += 1
        for key, sample in (("before", old), ("after", new)):
            over = da = dc = 0
            for i in range(p, p+3):
                over = max(over, min(a[i], c[i]) - sample[i], sample[i] - max(a[i], c[i]))
                da = max(da, abs(sample[i] - a[i]))
                dc = max(dc, abs(sample[i] - c[i]))
            row = result[key]
            row["out12"] += over > 12
            row["out24"] += over > 24
            row["mixed"] += min(da, dc) * 4 > motion
            row["distinct"] += min(da, dc) > 4
    return dict(pixels=count, **result)


def evaluate(path, output):
    if not path.stat().st_size or path.stat().st_size % edges.RECORD:
        raise ValueError("incomplete paired stream")
    output.mkdir(exist_ok=False)
    rows, contours = [], []
    digest = hashlib.sha256()
    with path.open("rb") as f:
        while raw := f.read(edges.RECORD):
            digest.update(raw)
            row, samples = edges.inspect(raw)
            row["index"] = len(rows)
            if not row["fallback"]:
                contours.append(dict(index=len(rows), **score(*samples, edges.q.WIDTH, edges.q.HEIGHT)))
            for tag, rgb in zip(edges.TAGS, samples):
                edges.q.png(output / f"{len(rows):02d}-{tag}.png", rgb, edges.q.WIDTH, edges.q.HEIGHT)
            rows.append(row)
    summary = dict(sha256=digest.hexdigest(), **edges.summarize(rows))
    summary["contours"] = dict(pixels=sum(r["pixels"] for r in contours))
    for k in ("before", "after"):
        summary["contours"][k] = {field: sum(r[k][field] for r in contours)
                                  for field in ("out12", "out24", "mixed", "distinct")}
    data = dict(summary=summary, frames=rows, contours=contours)
    (output / "edges.json").write_text(json.dumps(data, indent=2), "utf8")
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stream", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    stats = evaluate(args.stream, args.output)
    print(json.dumps(stats))
    sys.exit(1 if any(stats[k]["bad_fallbacks"] or stats[k]["drift"] for k in ("before", "after")) else 0)
