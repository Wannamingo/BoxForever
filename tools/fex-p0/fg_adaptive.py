"""Audit one matched pair of isolated ZeroFG QA series from RG Rotate."""
import argparse
import json
import math
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fg_bench as bench
from fg_heavy import playback, require

TITLES = {"Mad": "4156003b", "Race": "4541005b", "Garage": "4541005b",
          "Video": "4541005b", "Nfs": "4541007b"}
SLOTS = {"Mad": "4156003B.5/slot11", "Race": "4541005B.1/slot2", "Nfs": "4541007B.7/slot6"}
FAULT = re.compile(r"Fatal signal|FATAL EXCEPTION|device lost|VK_ERROR|interpolation failed|Vulkan error", re.I)


def validate(run, scenario, enabled, overlap):
    require(run["scenario"] == scenario and run["game"] == TITLES[scenario], "mixed games or scenes")
    require(run["fg"] is enabled, "mixed modes")
    meta = "\n".join(run["meta"])
    require("hle-mode: title " + run["game"] + ":" in meta.lower(), "wrong title")
    require('device "Mali-G52"' in meta and "driver 0x8800000" in meta and
            "640x480 into 720x540: bilinear" in meta, "GPU, driver or display changed")
    if scenario in SLOTS:
        require(SLOTS[scenario] + ".hxs: done in" in meta, "wrong or missing state")
    require(("NV2A surface barriers: consumer stages on Mali-G52" in meta) == overlap,
            "unexpected barrier path")
    pid = str(run["pid"])
    require(all(line.split()[1] == pid for line in run["meta"] + run["counters"]), "mixed process")
    counters = [line for line in run["counters"] if bench.COUNTERS.search(line)]
    require(len(counters) >= 16 if enabled else not counters, "unexpected ZeroFG counters")
    seconds = (run["stamps"][-1] - run["stamps"][0]) / 1e9
    require(19 <= seconds < 22 and 19 <= run["t1"] - run["t0"] < 22, "invalid sample duration")
    if scenario in ("Race", "Nfs"):
        offset = 6400 if scenario == "Race" else (16500 if enabled else 10500)
        actual = run["gas_start_ns"] / 1e6 - run["load_ms"]
        require(run["device_clock"] and offset <= actual <= offset + 100 and
                run["gas_ms"] == 23500 and 1.55 <= run["t0"] - run["gas_start_ns"] / 1e9 <= 2.1,
                "inconsistent accelerator timing")
        require(22 <= run["clock"][-1] < 25, "missing final capture")
        if scenario == "Nfs":
            require(run["speeds"][0] == 0 and run["speeds"][1] >= 25, "no motion")
    return playback(run)


def series(paths, overlap):
    runs = [json.loads(p.read_text(encoding="utf-8")) for p in paths]
    require(runs, "empty series")
    tag, enabled = runs[0]["scenario"], runs[0]["fg"]
    periods = []
    for path, run in zip(paths, runs):
        require(not FAULT.search(path.with_suffix(".log").read_text(encoding="utf-8")), "runtime error")
        periods.extend(validate(run, tag, enabled, overlap))
    if tag in ("Race", "Nfs"):
        require(len({r["pid"] for r in runs}) == len(runs), "repeated drive process")
    result = bench.summarize(runs)
    ns, guest, queued, short, missing = map(sum, zip(*periods))
    rates = sorted(n * 1e9 / delta for delta, n, *_ in periods)
    log = "\n".join(line for run in runs for line in run["counters"])
    result.update(scenario=tag, enabled=enabled, guest_fps=round(guest * 1e9 / ns, 3),
                  queued_original=round(queued * 1e9 / ns, 3), windows_qa=len(periods),
                  guest_p10=round(rates[math.ceil(0.1 * len(rates)) - 1], 3),
                  short_callbacks=short, missing_frames=missing,
                  slow=sum(map(int, re.findall(r"\bslow=(\d+)", log))),
                  relit=sum(map(int, re.findall(r"\brelit=(\d+)", log))),
                  worst_ms=round(max(g for r in runs for g in bench.intervals(r)), 3))
    return result


def compare(before, after):
    require(len(before) == len(after) and before, "unbalanced groups")
    prior = json.loads(before[0].read_text(encoding="utf-8"))
    # The control used optimized barriers only for MW.
    left = series(before, prior["scenario"] == "Nfs")
    right = series(after, True)
    require(left["sha"] != right["sha"], "same APK twice")
    require((left["scenario"], left["enabled"]) == (right["scenario"], right["enabled"]), "unmatched pair")
    return {"before": left, "after": right}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", nargs="+", required=True, type=Path)
    parser.add_argument("--after", nargs="+", required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(compare(args.before, args.after), indent=2))
