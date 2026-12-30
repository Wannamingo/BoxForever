"""Verify the offline evidence of a two-game 3.2.6 -> FEX P0 update on Rotate."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys
import tarfile
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
from upgrade_build import PKG, ROOT, check
from verify import digest, require

HDD = "files/native/hdd/"
STATES = "files/native/states/"
LIB = "files/library-catalog.json"


def snapshot(root, name):
    manifest = json.loads((root / (name + ".json")).read_text(encoding="utf-8"))
    path = root / (name + ".tar")
    require(digest(path) == manifest["archive"], f"{name}: damaged archive")
    files, docs = {}, {}
    with tarfile.open(path, "r:") as archive:
        for entry in archive:
            if entry.isdir():
                continue
            key = entry.name
            require(entry.isfile() and key not in files and ".." not in key and not key.startswith("/"),
                    f"{name}: unexpected entry {key}")
            stream = archive.extractfile(entry)
            files[key] = dict(bytes=entry.size, sha256=hashlib.file_digest(stream, "sha256").hexdigest())
            if key == LIB or key.startswith("shared_prefs/") or re.fullmatch(r"files/[^/]+\.json", key):
                docs[key] = archive.extractfile(entry).read()
    require(manifest["files"] == files, f"{name}: contents differ from manifest")
    return manifest, docs


def catalog(raw):
    cards = json.loads(raw)
    fields = ("title", "folder", "uri", "path", "size", "kind", "modified")
    return Counter(tuple(card[k] for k in fields) for card in cards)


def preferences(raw):
    result = {}
    for child in ET.fromstring(raw):
        key = child.attrib["name"]
        require(key not in result, f"duplicate preference {key}")
        value = (sorted(x.text or "" for x in child) if child.tag == "set"
                 else child.get("value", child.text or ""))
        result[key] = (child.tag, value)
    return result


def restoration(root, log, state):
    lines = (root / (log + ".log")).read_text(encoding="utf-8")
    require(not re.search(r"Fatal signal|FATAL EXCEPTION|host fault:", lines), "failure in " + log)
    pattern = (r"hakuX-native-state: load " + re.escape(f"/data/user/0/{PKG}/{state}")
               + r": done in (\d+) ms \(made by 3\.2\.6-ZeroFG-QA [^,]+, guest time ([\d.]+) s\)")
    loaded = re.search(pattern, lines)
    require(loaded, "missing 3.2.6 restoration in " + log)
    fps = re.search(r"hakuX-hle-fps: ([\d.]+) fps", lines[loaded.end():])
    require(fps and float(fps[1]) > 0, "no frames after " + log)
    return int(loaded[1]), loaded[2]


def identity(before, current, expected, code):
    app = current["app"]
    require(app["code"] == code and app["sha"] == expected["sha256"], "wrong installed APK")
    require(current["production"] == before["production"], "production APK changed")
    require(app["uid"] == before["app"]["uid"] and app["uid"].isdecimal(), "UID changed")

    def first(a):
        return re.search(r"firstInstallTime=([^\r\n]+)", a["info"])[1]

    require(first(app) == first(before["app"]), "clean installation")


def unchanged(before, now):
    changed = [p for p, f in before.items() if now.get(p) != f]
    require(not changed, f"changed or missing: {changed}")


def first_launch(files, now, initial, docs):
    prefs = "shared_prefs/x1box_prefs.xml"
    require(files.keys() == now.keys(), "file set changed")
    require(catalog(initial[LIB]) == catalog(docs[LIB]), "changed game or source")
    expected = dict(preferences(initial[prefs]), release_notes_version=("int", "72"))
    require(preferences(docs[prefs]) == expected, "global preferences changed")
    unchanged({p: f for p, f in files.items() if p not in (prefs, LIB)}, now)


def evidence(root):
    builds = {}
    for code, stem in [(70, "compact"), (72, "qa")]:
        directory = root / str(code)
        meta = directory / ("compact.json" if code == 70 else "meta.json")
        builds[code] = check(directory / (stem + ".apk"), code)
        require(builds[code] == json.loads(meta.read_text()), "APK metadata mismatch")
    require(builds[70]["signer"] == builds[72]["signer"], "different QA signers")
    before, initial = snapshot(root, "before")
    require(before["production"] == json.loads((root / "owner-before.json").read_text()), "owner mismatch")
    identity(before, before, builds[70], 70)
    files = before["files"]
    require(any(p.startswith(HDD) for p in files), "empty HDD")
    hxs = [p for p in files if p.startswith(STATES) and p.endswith(".hxs")]
    require(len({Path(p).parent for p in hxs}) >= 2, "need states from two games")
    cards = catalog(initial[LIB])
    require(len(cards) >= 3 and len({c[1] for c in cards}) >= 2, "incomplete library fixture")
    prefs = "shared_prefs/x1box_prefs.xml"
    old = preferences(initial[prefs])
    require(old["frame_rate_limit"] == ("int", "60") and old["release_notes_version"] == ("int", "70"),
            "unexpected global settings")
    game = preferences(initial["shared_prefs/per_game_settings.xml"])
    require(game["4156003B.5/fps_limit"] == ("string", "120"), "missing override")
    favorites = preferences(initial["shared_prefs/library_organization.xml"])
    require("4156003B.5" in json.loads(favorites["data"][1])["favorites"], "missing favorite")
    require({c[1] for c in cards} == set(old["gamesFolders"][1].splitlines()), "folders differ from cards")
    for suffix in ("/SaveGames", "/Profile 1"):
        require(any("/UDATA/" in p and p.endswith(suffix) and files[p]["bytes"] > 0 for p in files),
                "missing game data " + suffix)
    for name in ("installed", "launched", "after"):
        current, docs = snapshot(root, name)
        identity(before, current, builds[72], 72)
        if name == "after":
            post_game, post_docs = current, docs
        now = current["files"]
        require(files.keys() == now.keys(), f"{name}: file set changed")
        if name == "installed":
            unchanged(files, now)
        else:
            first_launch(files, now, initial, docs)
        print(name, "UID", current["app"]["uid"], len(now), "files verified")
    for key, title, slot, control in [("mad", "4156003B.5", 2, "madLoad326"),
                                      ("burn", "4541005B.1", 3, "burnControl326")]:
        state = f"{STATES}{title}/slot{slot}.hxs"
        creation = (root / f"{key}Save326.log").read_text(encoding="utf-8")
        require(state in hxs and f"hakuX-native-state: save /data/user/0/{PKG}/{state}: done" in creation,
                f"missing 3.2.6 save {state}")
        cold = (root / f"{key}Cold330.log").read_text(encoding="utf-8")
        require(f"hle-mode: title {title[:8].lower()}:" in cold and "state: load " not in cold and
                "savestate: booting" not in cold, "no independent cold start")
        original, guest = restoration(root, control, state)
        updated, stamp = restoration(root, key + "Load330", state)
        require(stamp == guest, "guest time changed")
        print(title, "HXS core load in ms", original, "->", updated, "guest", guest)
    if (root / "72/fixed.json").is_file():
        fixed = check(root / "72/fixed.apk", 72)
        require(fixed == json.loads((root / "72/fixed.json").read_text()), "wrong overlay APK")
        require(fixed["signer"] == builds[72]["signer"], "different overlay signer")
        patch, _ = snapshot(root, "fixedInstalled")
        final, last = snapshot(root, "fixedAfter")
        for stage in (patch, final):
            identity(before, stage, fixed, 72)
            require(files.keys() == stage["files"].keys(), "changed file list")
        require(post_game["files"] == patch["files"], "patch installation changed data")
        # In the post-patch UI test, select Resume, then restore Ask via Settings.
        ui = "shared_prefs/library_ui.xml"
        wanted = dict(preferences(post_docs[ui]), launch_mode=("string", "ask"), ask_on_launch=("boolean", "true"))
        require(preferences(last[ui]) == wanted, "unexpected library changes")
        unchanged({p: f for p, f in patch["files"].items() if p != ui}, final["files"])
        cold = (root / "mFixedCancelled.log").read_text(encoding="utf-8")
        require("hle-mode: title 4156003b:" in cold and "state: load " not in cold and
                "savestate: booting" not in cold, "unexpected resume after cancel")
        burn = STATES + "4541005B.1/slot3.hxs"
        ms, guest = restoration(root, "burnFixed330", burn)
        require(guest == restoration(root, "burnControl326", burn)[1], "wrong restored race")
        print("Patched QA: data verified, confirmed race restore in ms", ms)
    print("Manual check required: Madagascar can repeat the old delete prompt after HXS restore.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", nargs="?", type=Path, default=ROOT)
    evidence(parser.parse_args().directory)
