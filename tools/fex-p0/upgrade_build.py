"""Rebuild two isolated, same-signer APKs for an Android in-place migration test."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess as sp
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify as v

OLD = "99b6f6cb4c049f1f70b8dc28a97c46cc87a6c1ca"
NEW = "605218a9a27289e01d7921e2415f6dfe061c7843"
QA = "io.github.wannamingo.boxforever.fexmove"
PKG = QA + ".debug"
ROOT = v.OUTPUT / "migration"
SOURCES = {
    70: (OLD, v.RC.parent / "BoxForever-3.2.6-Release/assets/BoxForever-3.2.6-release.apk",
         "0a471d08f2762413db1743717eb409a275cef4a65328b0d13e57320cc8782623"),
    72: (NEW, v.OUTPUT / "zerofg-rotate/candidate31" / v.FULL_APK.name,
         "60ed258547e0aa6ccead16b2fa5100630a4e0e9b17f5c508e26c900109374e7d"),
}


def libraries(apk):
    with zipfile.ZipFile(apk) as z:
        return {name: hashlib.sha256(z.read(name)).hexdigest() for name in z.namelist()
                if name.startswith("lib/") and name.endswith(".so")}


def runtime_sections(data):
    """Compare every allocated ELF64 section, including flags, VA and size of BSS."""
    v.require(data.startswith(b"\x7fELF\x02\x01"), "expected ELF64 LE")
    start, = struct.unpack_from("<Q", data, 40)
    size, count, string_id = struct.unpack_from("<HHH", data, 58)
    table = [struct.unpack_from("<IIQQQQ", data, start + size * i) for i in range(count)]
    strings = table[string_id][4]
    sections = []
    for pos, kind, flags, address, offset, length in table:
        if flags & 2:
            name = data[strings+pos:data.index(b"\0", strings+pos)]
            payload = b"" if kind == 8 else data[offset:offset+length]
            sections.append((name, kind, flags, address, length, hashlib.sha256(payload).digest()))
    v.require(any(s[0] == b".text" for s in sections), "missing text")
    return sections


def check(apk, code):
    revision, original, expected = SOURCES[code]
    v.require(v.digest(original) == expected, "different reference APK")
    env, _ = v.gradle_command()
    sign = sp.check_output([v.BT / "apksigner.bat", "verify", "--print-certs", apk], env=env, text=True)
    signer = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", sign)
    v.require(len(signer) == 1, "expected one QA signer")
    info = sp.check_output([v.BT / "aapt.exe", "dump", "badging", apk]).decode("utf8", "replace")
    version = "3.2.6" if code == 70 else "3.3.0"
    v.require(info.startswith(f"package: name='{PKG}' versionCode='{code}' versionName='{version}-")
              and "application-debuggable" in info, "wrong application or version")
    native = libraries(apk)
    reference = libraries(original)
    v.require(len(native) == 15 and native.keys() == reference.keys(), "reference library set")
    with zipfile.ZipFile(apk) as built, zipfile.ZipFile(original) as base:
        for lib in native:
            if native[lib] != reference[lib]:
                v.require(code == 70 and runtime_sections(built.read(lib)) == runtime_sections(base.read(lib)),
                          f"runtime library mismatch {lib}")
    sp.check_call([v.BT / "zipalign.exe", "-c", "-P", "16", "4", apk])
    return dict(revision=revision, versionCode=code, package=PKG, reference=expected,
                sha256=v.digest(apk), signer=signer[0], libraries=native)


def build(code, fixed=False):
    revision, original, expected = SOURCES[code]
    v.require(v.digest(original) == expected, "reference digest")
    dest = ROOT / str(code)
    dest.mkdir(exist_ok=True, parents=True)
    apk = dest / ("compact.apk" if code == 70 else "qa.apk")
    if fixed:
        v.require(code == 72, "only fix the candidate")
        apk = dest / "fixed.apk"
    v.require(not apk.exists(), "preserve previous QA")
    source = dest / ("overlay-base.zip" if fixed else "source.zip")
    if fixed:
        v.require(not source.exists(), "preserve previous QA overlay")
        v.require((dest / "qa.apk").exists(), "build the baseline 72 QA first")
    else:
        v.require(not source.exists() and not (dest / "android").exists(), "use a fresh BF_P0_OUT")
    sp.run(["git", "archive", "--format=zip", "-o", source, revision, "android", "mods"],
           cwd=v.ROOT, check=True)
    with zipfile.ZipFile(source) as z:
        z.extractall(dest)
    android = dest / "android"
    v.require(not (android / "key.properties").exists(), "unexpected signing configuration")
    abi = android / "app/src/main/jniLibs" / v.ABI
    abi.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(original) as z:
        for lib in libraries(original):
            name = Path(lib).name
            if name in {"libandroidx.graphics.path.so", "libjnidispatch.so", "liblivekit_ffi.so",
                        "liblkjingle_peerconnection_so.so", "liblibrashader_capi.so"}:
                continue
            (abi / name).write_bytes(z.read(lib))
    # Only the exported Gradle file changes for the baseline pair.
    gradle = android / "app/build.gradle.kts"
    s = gradle.read_text(encoding="utf-8")
    if code == 70:
        s = s.replace('io.github.wannamingo.boxforever.zerofgadaptive"', QA + '"')
        s = s.replace('io.github.wannamingo.boxforever.onlinem1https"', QA + '"')
        s = s.replace("BoxForever ZeroFG QA", "BoxForever FEX Migration")
        s = s.replace("jniLibs.useLegacyPackaging = true",
                      'jniLibs.useLegacyPackaging = true\n    jniLibs.excludes += "**/libVkLayer_khronos_validation.so"')
        s = s.replace('jniLibs.keepDebugSymbols += setOf("**/*.so")', '')
        s = s.replace('    debug {', '    debug {\n      isShrinkResources = true')
    else:
        s = s.replace(v.FULL_PKG.removesuffix(".debug"), QA)
        s = s.replace("BoxForever FEX QA", "BoxForever FEX Migration")
    v.require(QA in s, "QA alias not set")
    gradle.write_text(s, encoding="utf-8")
    env, command = v.gradle_command()
    if fixed:
        changes = [
            "android/app/src/main/java/com/rfandango/haku_x/LauncherActivity.kt",
            "android/app/src/main/java/com/rfandango/haku_x/SaveStates.kt",
            "android/app/src/main/java/com/rfandango/haku_x/data/XboxMemory.kt",
            "android/app/src/test/java/com/rfandango/haku_x/data/XboxMemoryTest.kt",
            "android/app/src/main/res/values/state_compat.xml",
            "android/app/src/main/res/values-ru/state_compat.xml"
        ]
        for path in changes:
            shutil.copyfile(v.ROOT / path, dest / path)
    v.OUTPUT = dest
    goals = [":app:assembleDebug"]
    if fixed:
        goals.append(":app:testDebugUnitTest")
    v.run("fixed" if fixed else "build", [*command, "-PhakuxApplicationId=" + QA, "-PboxForeverCompactQa=true",
                    "-PboxForeverFrameGenerationQa=true", "-PboxForeverOnlineVoice=true",
                    "-PboxForeverOnlineOrigin=https://boxforever.net",
                    "-PboxForeverSlangJniLibs=" + (v.TC / "slang-jni").as_posix(),
                    "--stacktrace", *goals], cwd=android, env=env)
    built = android / "app/build/outputs/apk/debug/app-debug.apk"
    info = check(built, code)
    if code == 72:
        old = json.loads((ROOT / "70/compact.json").read_text())
        v.require(info["signer"] == old["signer"], "different QA signers")
    if fixed:
        v.record("fixed-overlay.json", {p: v.digest(dest / p) for p in changes})
        print(v.test_counts(android / "app/build/test-results/testDebugUnitTest"))
    shutil.copyfile(built, apk)
    v.record("compact.json" if code == 70 else ("fixed.json" if fixed else "meta.json"), info)
    print(code, info["sha256"], apk.stat().st_size, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("code", type=int, choices=SOURCES)
    parser.add_argument("--fixed", action="store_true")
    args = parser.parse_args()
    build(args.code, args.fixed)
