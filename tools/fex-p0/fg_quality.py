"""Inspect raw RGBA8 / RGB10A2 / RGBA8 ZeroFG triplets from an instrumented QA build."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys
import zlib

WIDTH, HEIGHT = 640, 480
HEADER = struct.Struct("<II")
BYTES = WIDTH * HEIGHT * 4
RECORD = HEADER.size + 3 * BYTES
RGB10 = tuple((n * 255 + 511) // 1023 for n in range(1024))


def png(path, rgb, w, h):
    """Export the original RGB samples without resize, filtering or lossy compression."""
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    rows = b"".join(b"\0" + rgb[i:i + 3 * w] for i in range(0, len(rgb), 3 * w))
    stream = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
              + chunk(b"IDAT", zlib.compress(rows, 3)) + chunk(b"IEND", b""))
    path.write_bytes(stream)


def inspect(raw, w=WIDTH, h=HEIGHT):
    if len(raw) != HEADER.size + w * h * 12:
        raise ValueError("incomplete triplet")
    seq, fallback = HEADER.unpack_from(raw)
    if fallback not in (0, 1):
        raise ValueError("invalid fallback flag")
    rgb = [bytearray(3 * w * h) for _ in range(3)]
    frames = [bytearray(w * h) for _ in range(3)]
    data = memoryview(raw)[HEADER.size:]
    count = w * h
    for i, (word,) in enumerate(struct.iter_unpack("<I", data)):
        plane, pos = divmod(i, count)
        if plane == 1:  # VK_FORMAT_A2B10G10R10_UNORM_PACK32
            r, g, b = RGB10[word & 1023], RGB10[(word >> 10) & 1023], RGB10[(word >> 20) & 1023]
        else:
            r, g, b = word & 255, (word >> 8) & 255, (word >> 16) & 255
        p = 3 * pos
        rgb[plane][p], rgb[plane][p + 1], rgb[plane][p + 2] = r, g, b
        frames[plane][pos] = (54 * r + 183 * g + 19 * b + 128) >> 8
    a, m, c = rgb
    stable = drift = changed = distinct = copies = 0
    gradient = [0, 0, 0]
    for i in range(count):
        j = i * 3
        motion = max(abs(a[j] - c[j]), abs(a[j + 1] - c[j + 1]), abs(a[j + 2] - c[j + 2]))
        delta = max(abs(m[j] - c[j]), abs(m[j + 1] - c[j + 1]), abs(m[j + 2] - c[j + 2]))
        copies += delta <= 1
        if motion <= 1:
            stable += 1
            drift += delta > 1
        if motion >= 22:
            changed += 1
            distinct += delta > 4 and max(abs(m[j + k] - a[j + k]) for k in range(3)) > 4
            if i >= w and i % w:
                for k, y in enumerate(frames):
                    gradient[k] += abs(y[i] - y[i - 1]) + abs(y[i] - y[i - w])
    result = dict(seq=seq, fallback=fallback, stable=stable, drift=drift, changed=changed,
                  distinct=distinct, current_matches=copies, gradient=gradient)
    return result, rgb


def analyze(path, output):
    if not path.stat().st_size or path.stat().st_size % RECORD:
        raise ValueError("invalid stream length")
    output.mkdir(parents=True, exist_ok=False)
    digest = hashlib.sha256()
    rows = []
    with path.open("rb") as f:
        while raw := f.read(RECORD):
            digest.update(raw)
            row, samples = inspect(raw)
            if rows and rows[-1]["seq"] >= row["seq"]:
                raise ValueError("non-monotonic frame sequence")
            row["index"] = len(rows)
            for tag, rgb in zip(("prev", "mid", "next"), samples):
                png(output / f"{len(rows):02d}-{tag}.png", rgb, WIDTH, HEIGHT)
            rows.append(row)
    usable = [r for r in rows if not r["fallback"]]
    gradient = [sum(r["gradient"][k] for r in usable) for k in range(3)]
    summary = dict(sha256=digest.hexdigest(), count=len(rows), fallback=len(rows) - len(usable),
                   bad_fallbacks=sum(r["fallback"] and r["current_matches"] != WIDTH * HEIGHT for r in rows),
                   copies=sum(r["current_matches"] == WIDTH * HEIGHT for r in usable), gradient=gradient)
    summary.update({key: sum(r[key] for r in usable) for key in ("stable", "drift", "changed", "distinct")})
    print(json.dumps(summary))
    print("largest changes", sorted(usable, key=lambda x: -x["changed"])[:5])
    (output / "quality.json").write_text(json.dumps(dict(summary=summary, frames=rows), indent=2), "utf8")
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stream", type=Path)
    parser.add_argument("new_folder", type=Path)
    args = parser.parse_args()
    stats = analyze(args.stream, args.new_folder)
    sys.exit(1 if stats["bad_fallbacks"] or stats["drift"] else 0)
