"""Recheck the recorded RG Rotate scenarios without installing or starting anything."""
import argparse
import json
import math
from pathlib import Path
import re
import statistics
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify as v


def latency(path):
    """Use actualPresentTime, dropping the empty and pending entries of the SF ring."""
    rows = path.read_text(encoding="utf-8").splitlines()
    v.require(rows and "SurfaceView" in rows[0] and v.FULL_PKG in rows[0], f"wrong layer in {path}")
    samples = [int(cols[1]) for row in rows[1:] if len(cols := row.split()) == 3]
    samples = [ts for ts in samples if 0 < ts < 2**62]
    v.require(len(samples) >= 60, f"short capture in {path}")
    intervals = sorted((b - a) / 1e6 for a, b in zip(samples, samples[1:]))
    v.require(intervals[0] > 0, f"unordered timestamps in {path}")
    return dict(frames=len(samples), fps=round(1000 / statistics.mean(intervals), 2),
                median_ms=round(statistics.median(intervals), 2),
                p95_ms=round(intervals[math.ceil(0.95 * len(intervals)) - 1], 2))


def zero_fg(log):
    """These are queued frames per reporting interval, not SurfaceFlinger presentations."""
    rows = re.findall(r"BoxForever-ZeroFG: queued: real=([\d.]+) midpoints=([\d.]+) total=([\d.]+) fps", log)
    v.require(rows, "missing ZeroFG counters")
    return dict(windows=len(rows), **{
        key: round(statistics.mean(map(float, values)), 2)
        for key, values in zip(("real", "midpoints", "total"), zip(*rows))
    })


def settings(folder, name):
    def mode(record):
        return json.loads((folder / f"{name}{record}-mode.json").read_text(encoding="utf-8"))

    exported = mode("Export")["exports"]
    imported = mode("Import")
    matches = [item for item in exported.values()
               if any(re.search(r'"launch_mode"\s*:\s*"' + name + '"', field) for field in item["mode"])]
    v.require(len(matches) == 1 and matches[0] in imported["exports"].values(), f"export changed for {name}")
    prefs = ET.fromstring("<map>" + imported["prefs"] + "</map>")
    current = prefs.findtext("string[@name='launch_mode']")
    legacy = prefs.find("boolean[@name='ask_on_launch']")
    expected = "false" if name == "start" else "true"
    v.require(current == name and legacy is not None and legacy.get("value") == expected, f"bad import for {name}")
    v.require(any(re.search(r'"ask_on_launch"\s*:\s*' + expected, f) for f in matches[0]["mode"]),
              f"legacy export changed for {name}")
    return matches[0]["sha256"]


def read_log(folder, label):
    files = list(folder.glob(label + "-[0-9]*.log"))
    v.require(len(files) == 1, f"expected one log for {label}")
    log = files[0].read_text(encoding="utf-8")
    v.require(not re.search("UnsatisfiedLinkError|FATAL EXCEPTION|fatal signal", log, re.I),
              f"failure in {label}")
    return log


def load_ms(log):
    match = re.search(r"hakuX-native-state: load .*?/4156003B\.5/slot11\.hxs: done in (\d+) ms", log)
    v.require(match, "expected Madagascar slot 11 load")
    return int(match.group(1))


def postflight(folder, apk):
    """Optional read-only comparison with the installed QA and the two test files."""
    v.require_rotate()
    path = v.adb("shell", "pm path " + v.FULL_PKG).removeprefix("package:")
    v.require(path.startswith("/data/app/") and path.endswith("/base.apk") and v.FULL_PKG in path,
              "unknown package path")
    v.require(v.adb("shell", "sha256sum", path).split()[0] == apk, "different QA package on device")
    before = json.loads((folder / "fixture.json").read_text(encoding="utf-8"))
    results = {}
    for rel in ("files/native/hdd/Partition1/UDATA/4156003b/4D5C8B0D6357/SaveGames",
                "files/native/states/4156003B.5/slot11.hxs"):
        sha = v.adb("shell", "run-as", v.FULL_PKG, "sha256sum", rel).split()[0]
        v.require(sha == before[rel], f"fixture changed at {rel}")
        results[rel] = sha
    return dict(apk=apk, files=results)


def report(folder, device):
    def read(label):
        return read_log(folder, label)

    info = json.loads((folder.parent / "full-qa.json").read_text(encoding="utf-8"))
    apk = v.digest(folder.parent / v.FULL_APK.name)
    v.require(info["package"] == v.FULL_PKG and info["apk"] == apk, "wrong local full QA")
    previous = folder / "postflight.json"
    if previous.exists():
        recorded = json.loads(previous.read_text(encoding="utf-8"))
        v.require(recorded["device"]["apk"] == apk, "recordings belong to another APK")
    frames = {key: latency(folder / (key + "-latency.txt"))
              for key in ("fgOff", "fgOn", "fgOn2", "fgBack", "b3test")}
    mad = read("fgBack")
    burnout = read("b3test")
    v.require("4156003b" in mad.lower() and "4541005b" in burnout.lower(), "unexpected title IDs")
    v.require(mad.rfind("Adaptive state=0") > mad.rfind("queued: real=") >= 0, "missing switch back to Off")
    fg = {"madagascar": zero_fg(mad), "burnout3": zero_fg(burnout)}
    v.require(fg["madagascar"]["midpoints"] > 0, "no generated frames")
    v.require(fg["burnout3"]["real"] >= 55 and fg["burnout3"]["midpoints"] == 0,
              "check ZeroFG bypass on the 60 FPS intro")
    v.require("start auto auto auto cold" in read("startLaunch"), "no cold start after Start import")
    times = dict(quick=load_ms(read("restored106")), resume=load_ms(read("resumeLaunch2")))
    hashes = {mode: settings(folder, mode) for mode in ("resume", "start", "ask")}
    v.require(len(set(hashes.values())) == 3, "expected three different backups")
    status, payload = (folder / "catalog.txt").read_text(encoding="utf-8").split("\n", 1)
    v.require(status == "status=200", "profile catalog unavailable")
    profiles = json.loads(payload)["profiles"]
    forza = sorted(p["id"] for p in profiles if p.get("titleId", "").upper() == "4D53006E")
    v.require(len(forza) >= 2, "check Forza profile availability")
    return dict(apk=apk, surface=frames, queued=fg, state_ms=times, settings_sha256=hashes,
                profiles=len(profiles), forza=forza, device=postflight(folder, apk) if device else None)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", action="store_true", help="also read back APK, SaveGames and HXS hashes")
    args = parser.parse_args()
    base = v.OUTPUT / "rotate-full"
    data = report(base, args.device)
    print(json.dumps(data, indent=2))
    v.record("rotate-full/postflight.json" if args.device else "rotate-full/summary.json", data)
