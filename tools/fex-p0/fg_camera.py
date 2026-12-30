"""Replay the reduced ZeroFG scene guard on 640x480 RGBA8 pairs and controlled cuts."""
import argparse
import json
from pathlib import Path
import struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_edges as edges
import fg_quality as q


# Approximate UNORM texture reads and float thresholds in framegen_guard_shader.h.
def f32(n):
    return struct.unpack("<f", struct.pack("<f", n))[0]


UNORM = [f32(i / 255) for i in range(256)]
DIST = [[f32(abs(x - y)) for y in UNORM] for x in UNORM]
OFFSETS = [4 * d for r in (3, 8) for d in (r, -r, q.WIDTH * r, -q.WIDTH * r)]
GRID = [4 * ((2 * y + 1) * q.HEIGHT // 32 * q.WIDTH + (2 * x + 1) * q.WIDTH // 32)
        for y in range(16) for x in range(16)]


def distance(a, p, b, t):
    return max(DIST[a[p]][b[t]], DIST[a[p + 1]][b[t + 1]], DIST[a[p + 2]][b[t + 2]])


def repeat(changed, stable, severe, matches, reduced=True):
    compatible = (reduced and changed < 56 and stable >= 144 and severe <= 10
                  and 2 * matches >= changed and changed - matches <= 20)
    return changed >= 30 and not compatible


def classify(a, b):
    if len(a) != q.BYTES or len(b) != q.BYTES:
        raise ValueError("expected two complete 640x480 RGBA8 frames")
    changed = stable = severe = matches = 0
    for p in GRID:
        d = distance(a, p, b, p)
        stable += d <= UNORM[8]
        severe += d >= UNORM[128]
        if d >= UNORM[22]:
            changed += 1
            matches += any(distance(a, p + off, b, p) <= UNORM[16] for off in OFFSETS)
    return dict(changed=changed, stable=stable, severe=severe, matches=matches,
                old=changed >= 30, new=repeat(changed, stable, severe, matches))


def replay(path):
    if not path.stat().st_size or path.stat().st_size % edges.RECORD:
        raise ValueError("invalid paired stream")
    rows = []
    with path.open("rb") as stream:
        while raw := stream.read(edges.RECORD):
            seq, gpu = q.HEADER.unpack_from(raw)
            if gpu > 1 or (rows and rows[-1]["seq"] >= seq):
                raise ValueError("invalid header or sequence")
            p = q.HEADER.size
            data = memoryview(raw)[p:]
            score = classify(data[:q.BYTES], data[2 * q.BYTES:3 * q.BYTES])
            rows.append(dict(index=len(rows), seq=seq, gpu=gpu, **score))
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pairs", type=Path)
    parser.add_argument("--gpu", choices=["old", "new"], required=True)
    args = parser.parse_args()
    frames = replay(args.pairs)
    print(json.dumps(dict(old=sum(r["old"] for r in frames), new=sum(r["new"] for r in frames),
                          mismatches=[r["index"] for r in frames if r[args.gpu] != r["gpu"]],
                          frames=frames), indent=2))
