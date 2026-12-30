"""Replay the Madagascar migration evidence checks on local Rotate archives."""
import json
from pathlib import Path
import re
import struct
import sys
import tarfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from upgrade_build import PKG, libraries
from upgrade_check import HDD, LIB, STATES, catalog, identity, snapshot, unchanged
from verify import OUTPUT, digest, require

SAVE = HDD + "Partition1/UDATA/4156003b/4D5C8B0D6357/SaveGames"
MAD = STATES + "4156003B.5/"
BURN = STATES + "4541005B.1/slot3.hxs"
RETRY = "Madagascar: cleared stale 3.2.6 MemCard error for SaveGames retry"


def restored(root, label, archive, state, retry, version):
    log = (root / (label + ".log")).read_text("utf-8")
    require(not re.search(r"Fatal signal|FATAL EXCEPTION|host fault:", log), label + ": crash")
    with tarfile.open(root / (archive + ".tar"), "r:") as tar:
        header = tar.extractfile(state).read(229)
    require(header[:4] == b"HXS1" and header[197:229].split(b"\0")[0].decode() == version,
            label + ": state provenance")
    guest = struct.unpack_from("<Q", header, 180)[0] / 1e9
    path = re.escape(f"/data/user/0/{PKG}/{state}")
    match = re.search(r"hakuX-native-state: load " + path + r": done in (\d+) ms \(made by "
                      + re.escape(version) + r" [^,]+, guest time ([\d.]+) s\)", log)
    require(match and abs(guest - float(match[2])) <= 0.051, label + ": restore time")
    require(log.count(RETRY) == int(retry), label + ": unexpected workaround count")
    tail = log[match.end():]
    require(re.search(r"BoxForever-QA: playback: .* guest=[1-9]\d* queued=[1-9]", tail),
            label + ": no frames after restore")
    if version.startswith("3.2.6") and state.startswith(MAD):
        require(r"\4156003b\4D5C8B0D6357\SaveGames ->" in tail, label + ": no HDD open")
    print(f"{label} {version} {state} {match[1]} ms, guest {match[2]} s, retry={retry}")


def main(root):
    legacy, docs = snapshot(root, "legacyBefore")
    installed, _ = snapshot(root, "fixInstalled")
    pre, _ = snapshot(root, "preFix2")
    post, _ = snapshot(root, "finalInstalled")
    saved, _ = snapshot(root, "saved5")
    final, after = snapshot(root, "verified")
    original, _ = snapshot(root, "original")
    require(original["production"] == legacy["production"], "production package changed")
    require(legacy["app"]["code"] == 70 and legacy["files"] == installed["files"]
            and pre["files"] == post["files"], "data changed during APK replacement")
    progress = "c98164fb309d131a255db6e3918d1d7faa2503afdfbd0b5b06bd84215e047a4e"
    require(legacy["files"][SAVE] == dict(bytes=8424, sha256=progress), "progress fixture")
    require(legacy["files"][MAD + "slot2.hxs"] == original["files"][MAD + "slot2.hxs"], "old HXS changed")
    for step, items in (("fix", (installed, pre)), ("fix2", (post, saved, final))):
        apk = root / (step + ".apk")
        meta = json.loads(apk.with_suffix(".json").read_text("utf-8"))
        require(meta["sha256"] == digest(apk) and meta["package"] == PKG
                and libraries(apk) == meta["libraries"], "different QA APK")
        for item in items:
            identity(legacy, item, meta, 72)
            unchanged({p: v for p, v in legacy["files"].items() if p.startswith((HDD, STATES))}, item["files"])
    expected_hdd = {p: v for p, v in original["files"].items() if p.startswith(HDD)}
    expected_hdd[SAVE] = legacy["files"][SAVE]
    require(expected_hdd == {p: v for p, v in final["files"].items() if p.startswith(HDD)}, "final HDD")
    require(catalog(docs[LIB]) == catalog(after[LIB]), "library drift")
    require(json.loads((root / "qa-tunnel.json").read_text())["files"] ==
            json.loads((root / "qa-tunnel-final.json").read_text()), "temporary QA copies")
    for n, retry in ((2, True), (3, False), (4, True)):
        restored(root, f"list{n}", "legacyBefore", MAD + f"slot{n}.hxs", retry, "3.2.6-ZeroFG-QA")
    restored(root, "burnout", "legacyBefore", BURN, False, "3.2.6-ZeroFG-QA")
    require(saved["files"][MAD + "slot5.hxs"] == final["files"][MAD + "slot5.hxs"], "new HXS drift")
    cold = (root / "coldLevel.log").read_text("utf-8")
    require("hakuX-native-state: load " not in cold and RETRY not in cold and
            r"\4156003b\4D5C8B0D6357\SaveGames ->" in cold, "no independent HDD control")
    restored(root, "resume", "saved5", MAD + "slot5.hxs", False, "3.3.0-FEX-P0-QA")
    print("HDD, original HXS, catalog, app identity and QA restore checks passed")


if __name__ == "__main__":
    main(OUTPUT / "madagascar-hxs")
