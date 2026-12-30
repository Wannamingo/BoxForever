"""Verify the paired slot-6 runs and profile completed NV2A and image reads."""
import argparse
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_heavy as heavy

GATE = re.compile(r"report gate: (\d+) reads .*?, ([\d.]+) ms in all, (\d+) given up, (\d+) at once")
DISC = re.compile(r"BoxForever-XISO: ns=(\d+) cpu=(\d+) bytes=(\d+) cpu_ns=(\d+) small=(\d+) "
                  r"small_ns=(\d+) slow=(\d+) bg=(\d+) bg_bytes=(\d+) bg_ns=(\d+) errors=(\d+)")
DISC_FIELDS = ("ns", "cpu", "bytes", "cpu_ns", "small", "small_ns", "slow",
               "bg", "bg_bytes", "bg_ns", "errors")


def delta(rows):
    if len(rows) < 2:
        return None
    for a, b in zip(rows, rows[1:]):
        heavy.require(b[0] > a[0] and all(x <= y for x, y in zip(a, b)), "counter reset")
    return [b - a for a, b in zip(rows[0], rows[-1])]


def counters(run, lines):
    gates, disc = [], []
    for line in lines:
        gate, io = GATE.search(line), DISC.search(line)
        if not (gate or io):
            continue
        stamp, pid = line.split()[:2]
        stamp = float(stamp)
        if not run["t0"] <= stamp <= run["t1"]:
            continue
        heavy.require(pid == str(run["pid"]), "mixed native PIDs")
        if gate:
            gates.append([stamp, *map(float, gate.groups())])
        if io:
            disc.append(list(map(int, io.groups())))
    # The report gate logs only when the count changes. Do not extrapolate
    # a quiet tail or compare its absolute counts across different processes.
    g = delta(gates)
    d = delta(disc)
    if d:
        heavy.require(d[0] >= 15_000_000_000 and all(0 < b[0] - a[0] < 2_000_000_000
                                                     for a, b in zip(disc, disc[1:])), "incomplete disc trace")
    return dict(gate=dict(zip(("seconds", "waits", "ms", "timeouts", "held"), g)) if g else None,
                xiso=dict(zip(DISC_FIELDS, d)) if d else None)


def aggregate(paths):
    rows = [heavy.read_run(p) for p in paths]
    heavy.require(len(set(r["pid"] for r in rows)) == len(rows), "repeated process")
    heavy.require(len(set(r["sha"] for r in rows)) == 1, "mixed APKs")
    heavy.require(all(not r["fg"] for r in rows), "expected ZeroFG off")
    totals = heavy.summarize(rows)
    runs = []
    for p, r in zip(paths, rows):
        log = p.with_suffix(".log").read_text("utf8")
        heavy.require("4541007B.7/slot6.hxs: done in" in log, "state not restored")
        heavy.require(not re.search(r"Fatal signal|FATAL EXCEPTION|device lost|VK_ERROR|"
                                    r"BoxForever-ZeroFG: queued:|Vulkan error", log, re.I), "fault or ZeroFG")
        if r.get("device_clock"):
            heavy.require(1.55 <= r["t0"] - r["gas_start_ns"] / 1e9 <= 2.1, "late sampling")
        runs.append(dict(name=p.stem, elapsed=r["clock"][-1], speed=r["speeds"][-1],
                         summary=heavy.summarize([r]), **counters(r, log.splitlines())))
    return dict(sha=rows[0]["sha"], summary=totals, runs=runs)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", nargs="+", type=Path)
    print(json.dumps(aggregate(parser.parse_args().files), indent=2))
