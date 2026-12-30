"""Offline RC1 and FEX P0 verification. Only Qa, Install and InstallFull contact the test device."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = Path(os.environ.get("BF_P0_OUT", ROOT.parent / "p0-build")).resolve()
BASE = "6b6f10f83cb3d6c7daf3d1d5d9a0673c53fe38d9"
FEX = "52018bf46a8279b22bce738548ab3f40db467064"
TC = Path(os.environ.get("BF_TOOLCHAIN", ROOT.parent.parent / "Build-D/toolchain-next")).resolve()
SDK = TC / "sdk"
CMAKE = SDK / "cmake/3.31.6/bin"
NDK = SDK / "ndk/29.0.14206865"
ABI = "arm64-v8a"
RC = Path(os.environ.get("BF_RC1", ROOT.parent.parent / "BoxForever-3.3.0-Release"))
APK = RC / "assets/BoxForever-3.3.0-release.apk"
CORE = "lib/arm64-v8a/libhakuxcore.so"


def git(*args, repo=ROOT):
    return sp.check_output(["git", "--no-optional-locks", "-C", repo, *args], text=True).strip()


def require(condition, msg):
    if not condition:
        raise RuntimeError(msg)


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def record(name, data):
    dest = OUTPUT / name
    dest.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(dest, flush=True)


def run(label, command, **kwargs):
    log = OUTPUT / (label + ".log")
    print(label, "->", log, flush=True)
    with log.open("wb") as stream:
        status = sp.run(command, cwd=kwargs.pop("cwd", ROOT), stdout=stream, stderr=sp.STDOUT, **kwargs)
    lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
    if status.returncode:
        print("\n".join(line[:550] for line in lines[-40:]))
        raise RuntimeError(f"{label} exited {status.returncode}")
    print("\n".join(line[:250] for line in lines[-6:]), flush=True)


def verify_archive():
    source = RC / "assets/BoxForever-3.3.0-android-source.zip"
    artifacts = {}
    for path, want in [(APK, "527dd616021b77a228584b9d7c4a853a95e45d646e260a8c40009f04b8d291cd"),
                       (source, "cde5138d601553f417e9d6fa081e792c6f3e273292f8caf180ca94aa1fbe9224")]:
        sha = digest(path)
        require(sha == want, f"RC1 mismatch: {path.name}")
        with zipfile.ZipFile(path) as archive:
            require(archive.testzip() is None, f"bad archive {path.name}")
        artifacts[path.name] = sha
    with zipfile.ZipFile(APK) as apk:
        libs = {n: hashlib.sha256(apk.read(n)).hexdigest() for n in apk.namelist()
                if n.startswith("lib/") and n.endswith(".so")}
    require(len(libs) == 15 and libs[CORE] ==
            "6d3fab74f713bebd5761f1700e5d1be170b185783f35e0ddbff4368598183e5a", "unexpected RC1 binaries")
    require(git("rev-parse", BASE + ":external/fex") == FEX, "wrong FEX pin")
    record("rc1.json", dict(base=BASE, fex=FEX, artifacts=artifacts, libraries=libs))


def fex_dir():
    src = ROOT / "external/fex"
    if not (src / "CMakeLists.txt").exists():
        src = RC.parent / "Build-C/Native/bf106/source/external/fex"
    return Path(os.environ.get("BF_FEX", src)).resolve()


def dependency_dir():
    deps = ROOT / "native-deps"
    if not (deps / "SDL3").is_dir():
        deps = RC.parent / "BoxForever-next-58e7a7d/source/native-deps"
    return Path(os.environ.get("BF_DEPS", deps)).resolve()


def extra_dirs():
    rtc = RC.parent / "BoxForever-Online-M0-QA"
    channel = Path(os.environ.get("BF_CHANNEL", rtc / "deps/libdatachannel"))
    mbed = Path(os.environ.get("BF_MBEDTLS", rtc / "mbedtls-android/lib/cmake/MbedTLS"))
    fg = Path(os.environ.get("BF_ZEROFG", RC.parent / "BoxForever-ZeroFG-QA/orion-source/app/src/main/cpp/zerofg"))
    require(all(p.is_dir() for p in (channel, mbed, fg)), "missing Online or ZeroFG inputs")
    return channel, mbed, fg


def native(source=ROOT, run_id=""):
    """Build the small QA core or the feature-complete core in a separate directory."""
    if source == ROOT:
        git("diff", "--exit-code", "--quiet", "--", "native", "hw")
        require(git("rev-parse", ":external/fex") == FEX, "unexpected FEX gitlink")
    shim = OUTPUT / "python3.cmd"
    shim.write_text('@"' + sys.executable + '" %*\n', encoding="utf-8")
    os.environ["PATH"] = str(OUTPUT) + os.pathsep + os.environ["PATH"]
    # FEX compresses the generated manpage using gzip -kf9n, absent on Windows.
    if (OUTPUT / "gzip.cmd").exists() or not shutil.which("gzip"):
        (OUTPUT / "gzip.cmd").write_text(
            '@"' + sys.executable + '" -I "' + str(Path(__file__).resolve()) + '" Manpage %*\n',
            encoding="utf-8")
    print("python3", shutil.which("python3"), "gzip", shutil.which("gzip"), flush=True)
    src = fex_dir()
    deps = dependency_dir()
    print("CMake", CMAKE, "compiler", NDK, "FEX", src, "deps", deps, flush=True)
    require((src / "CMakeLists.txt").is_file(), "BF_FEX must point to a complete FEX checkout")
    require(git("rev-parse", "HEAD", repo=src) == FEX, "FEX revision mismatch")
    changes = git("status", "--porcelain", "--untracked-files=no", repo=src)
    # Reject tracked source changes, including in the recursively pinned submodules.
    delta = sp.check_output(["git", "-C", src, "diff", "--binary", "HEAD"])
    submodules = git("submodule", "status", "--recursive", repo=src).splitlines()
    for entry in submodules:
        require(not entry.startswith(("+", "U", "-")), "FEX submodule drift: " + entry)
    for folder in [src, *(src / m.split()[1] for m in submodules)]:
        if folder == src / "External/range-v3/doc/gh-pages":
            continue  # Local generated documentation is outside the build.
        dirty = git("diff", "--name-only", "--ignore-submodules=dirty", "HEAD", repo=folder)
        require(not dirty, f"modified FEX inputs in {folder}: {dirty}")
    require((deps / "SDL3").is_dir(), "set BF_DEPS to the native-deps folder")
    build = OUTPUT / (run_id + "native")
    options = [
        "-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release",
        "-DCMAKE_MAKE_PROGRAM=" + (CMAKE / "ninja.exe").as_posix(),
        "-DCMAKE_TOOLCHAIN_FILE=" + (NDK / "build/cmake/android.toolchain.cmake").as_posix(),
        "-DANDROID_ABI=" + ABI, "-DANDROID_PLATFORM=android-28",
        "-DHAKUX_FEX_DIR=" + src.as_posix(), "-DNC_DEPS=" + deps.as_posix(),
        "-DHAKUX_LIBRASHADER_HEADERS=" + (TC / "librashader/include").as_posix(),
        "-DHAKUX_LTO=ON", "-DHAKUX_ARCH=", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON",
    ]
    if run_id:
        # Keep the archive's optional native features in the RC1 comparison.
        # ThinLTO local symbol names can vary by source path. Strip at link
        # time so they cannot affect the build ID of the shipped library.
        channel, mbed, fg = extra_dirs()
        maps = " ".join(f"-ffile-prefix-map={p.as_posix()}=/bf/{target}"
                        for p, target in [(source, "src"), (build, "build"), (src, "fex"), (deps, "deps")])
        maps += " -fdebug-compilation-dir=/bf/build"
        options += ["-DHAKUX_ONLINE_M0=" + channel.as_posix(), "-DMbedTLS_DIR=" + mbed.as_posix(),
                    "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--strip-all",
                    "-DHAKUX_ZEROFG_DIR=" + fg.as_posix(), "-DCMAKE_C_FLAGS=" + maps,
                    "-DCMAKE_CXX_FLAGS=" + maps]
    info = dict(tree=git("rev-parse", BASE + "^{tree}") if source != ROOT else git("write-tree"),
                revision=BASE if source != ROOT else git("rev-parse", "HEAD"), fex=FEX, options=options,
                ndk=(NDK / "source.properties").read_text("utf-8"),
                cmake=sp.check_output([CMAKE / "cmake.exe", "--version"], text=True).splitlines()[0],
                submodules=submodules, fex_changes=changes.splitlines(),
                fex_patch_sha256=hashlib.sha256(delta).hexdigest())
    info["source_sha256"] = {p: digest(source / p) for p in
                             ["native/kernel/paging.c", "native/kernel/io.c", "native/kernel/kernel.c",
                              "native/kernel/kernel.h", "native/CMakeLists.txt"]}
    for folder in ("native", "hw"):
        info[folder + "_tree"] = git("rev-parse", info["tree"] + ":" + folder)
    record(run_id + "native-inputs.json", info)
    run(run_id + "configure", [CMAKE / "cmake.exe", "-S", source / "native", "-B", build, *options])
    run(run_id + "compile", [CMAKE / "cmake.exe", "--build", build, "--parallel", "6",
                    "--target", "hakuxcore", "boxforever_chd", "boxforever_xdelta"])
    outputs = {str(f.relative_to(build)): digest(f) for f in build.rglob("*.so")}
    require("libhakuxcore.so" in outputs, "core missing")
    record(run_id + "native-libraries.json", outputs)
    return outputs


def repro():
    verify_archive()
    inputs()
    for trial in ("a", "b"):
        label = "clean-" + trial + "-"
        source = OUTPUT / (label + "src")
        require(not source.exists() and not (OUTPUT / (label + "native")).exists(),
                "Repro needs a new BF_P0_OUT directory")
        with zipfile.ZipFile(RC / "assets/BoxForever-3.3.0-android-source.zip") as archive:
            archive.extractall(source)
        sub = source / "BoxForever-3.3.0"
        if sub.exists():
            source = sub
        require((source / "native/CMakeLists.txt").exists(), "unexpected RC1 zip layout")
        built = native(source, label)
        strip = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
        folder = OUTPUT / (label + "stripped")
        folder.mkdir(exist_ok=True)
        for rel in built:
            dest = folder / Path(rel).name
            sp.run([strip, "--strip-unneeded", "-o", dest, OUTPUT / (label + "native") / rel], check=True)
    compare()


def check():
    verify_archive()
    prior = Path(os.environ.get("BF_326", RC.parent / "BoxForever-3.2.6-Release/assets/BoxForever-3.2.6-release.apk"))
    jmp = Path(os.environ.get("BF_JMP", RC.parent / "BoxForever-FEX-Release-Candidate/jmp-qa3"
                              / "BoxForever-3.2.7-FEX-JMP-QA3.apk"))
    expected = json.loads((OUTPUT / "rc1.json").read_text())["libraries"]
    with zipfile.ZipFile(jmp) as archive:
        actual = {name: hashlib.sha256(archive.read(name)).hexdigest() for name in archive.namelist()
                  if name.startswith("lib/") and name.endswith(".so")}
    require(actual == expected, "JMP QA3 native set mismatch")
    signers = {}
    perms = []
    for path, version, code in ((prior, "3.2.6", 70), (APK, "3.3.0", 72)):
        manifest = sp.check_output([BT / "aapt.exe", "dump", "badging", path]).decode("utf8", "replace")
        require(manifest.startswith(f"package: name='io.github.wannamingo.boxforever' versionCode='{code}' "
                                    f"versionName='{version}'"), "unexpected signed package")
        perms.append(sorted(row for row in manifest.splitlines() if row.startswith("uses-permission")))
        cert = sp.check_output([BT / "apksigner.bat", "verify", "--print-certs", path],
                               env=dict(os.environ, JAVA_HOME=str(TC / "jdk21"))).decode("utf8", "replace")
        signers[version] = [row.split()[-1] for row in cert.splitlines() if "certificate SHA-256 digest:" in row]
    require(perms[0] and perms[0] == perms[1], "permission change")
    require(signers["3.2.6"] == signers["3.3.0"] ==
            ["33704796afc33985ac69d5a8ac0b9b0e519cae967924b2abe3316cd3b43087e8"], "wrong signed APKs")
    record("preflight.json", dict(signers=signers, permissions=perms[0], previous_apk=digest(prior),
                                 jmp=digest(jmp), jmp_matches=len(actual), device_upgrade_tested=False))
    print("RC1 and signed update metadata OK, 15/15 ARM64 libraries match JMP QA3")


def test():
    src = ROOT / "tests/native/paging"
    host = OUTPUT / "host"
    run("host-config", ["cmake", "-S", src, "-B", host, "-G", "Visual Studio 17 2022", "-A", "x64",
                        "-DBF_VULKAN_HEADERS=" + (fex_dir() / "External/Vulkan-Headers/include").as_posix()])
    run("host-build", ["cmake", "--build", host, "--config", "Release"])
    run("host-tests", ["ctest", "--test-dir", host, "-C", "Release", "-V", "--no-tests=error"])
    android = OUTPUT / "android-tests"
    run("arm-config", [CMAKE / "cmake.exe", "-S", src, "-B", android, "-G", "Ninja",
                       "-DCMAKE_BUILD_TYPE=Release",
                       "-DCMAKE_MAKE_PROGRAM=" + (CMAKE / "ninja.exe").as_posix(),
                       "-DCMAKE_TOOLCHAIN_FILE=" + (NDK / "build/cmake/android.toolchain.cmake").as_posix(),
                       "-DANDROID_ABI=" + ABI, "-DANDROID_PLATFORM=android-28"])
    run("arm-build", [CMAKE / "cmake.exe", "--build", android])


BT = SDK / "build-tools/36.1.0"
PKG = "io.github.wannamingo.boxforever.fexp0.debug"
FULL_PKG = "io.github.wannamingo.boxforever.fexp0full.debug"
FULL_APK = OUTPUT / "BoxForever-3.3.0-FEX-P0-full-qa.apk"
DEBUG = ROOT / "android/app/build/outputs/apk/debug/app-debug.apk"
SERIAL = os.environ.get("ANDROID_SERIAL", "")
ADB = [SDK / "platform-tools/adb.exe", "-s", SERIAL]


def gradle_command():
    env = dict(os.environ, JAVA_HOME=str(TC / "jdk21"), GRADLE_USER_HOME=str(TC / "gradle"),
               ANDROID_HOME=str(SDK), ANDROID_SDK_ROOT=str(SDK))
    env["PATH"] = os.pathsep.join(map(str, [TC / "jdk21/bin", SDK / "platform-tools",
                                        Path(env["SYSTEMROOT"]) / "System32", env["SYSTEMROOT"]]))
    gradle = next((TC / "gradle/wrapper/dists/gradle-9.1.0-bin").rglob("gradle.bat"))
    return env, [gradle, "--offline", "--no-daemon", "--max-workers=3",
                 "-Dorg.gradle.java.home=" + (TC / "jdk21").as_posix(),
                 "-Pkotlin.compiler.execution.strategy=in-process"]


def test_counts(xml):
    import xml.etree.ElementTree as ET
    results = [ET.parse(p).getroot().attrib for p in xml.glob("TEST-*.xml")]
    counts = {k: sum(int(r[k]) for r in results) for k in ("tests", "errors", "failures", "skipped")}
    require(counts["tests"] >= 494 and not (counts["failures"] or counts["errors"] or counts["skipped"]),
            "check Gradle test results")
    return counts


def verify_core_inputs(meta, tree):
    # The GPU and frame generation code is compiled from hw/xbox/hle, outside native/.
    git("diff", "--exit-code", "--quiet", "--", "native", "hw")
    require(git("rev-parse", tree + ":external/fex") == FEX, "unexpected FEX gitlink")
    for folder in ("native", "hw"):
        expected = meta.get(folder + "_tree")
        if not expected:  # Older build metadata only recorded the enclosing tree.
            expected = git("rev-parse", (meta.get("tree") or meta["index_tree"]) + ":" + folder)
        require(git("rev-parse", tree + ":" + folder) == expected, f"{folder} sources changed after build")
    require(all(digest(ROOT / p) == sha for p, sha in meta["source_sha256"].items()),
            "native input hash mismatch")


def app():
    meta = json.loads((OUTPUT / "native-inputs.json").read_text())
    verify_core_inputs(meta, git("write-tree"))
    outputs = json.loads((OUTPUT / "native-libraries.json").read_text())
    target = ROOT / "android/app/src/main/jniLibs" / ABI
    require(ROOT in target.resolve().parents, "JNI output outside worktree")
    target.mkdir(exist_ok=True, parents=True)
    strip = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
    libs = {"lib" + name + ".so" for name in (
        "hakuxcore", "SDL3", "boxforever_chd", "boxforever_xdelta", "hook_impl",
        "gsl_alloc_hook", "kgsl_context_hook", "file_redirect_hook", "main_hook")}
    require({p.name for p in target.glob("*.so")} <= libs, "unexpected QA libraries")
    for rel, sha in outputs.items():
        src = OUTPUT / "native" / rel
        if src.name in libs:
            require(digest(src) == sha, f"changed native library: {src}")
            sp.run([strip, "--strip-unneeded", "-o", target / src.name, src], check=True)
            libs.remove(src.name)
    require(not libs, f"missing libraries: {libs}")
    env, command = gradle_command()
    run("gradle", [*command, "-PboxForeverCompactQa=true",
                   "-PhakuxApplicationId=" + PKG.removesuffix(".debug"),
                   "-PboxForeverSlangJniLibs=" + (TC / "slang-jni").as_posix(),
                   ":app:testDebugUnitTest", ":app:assembleDebug"], env=env, cwd=ROOT / "android")
    counts = test_counts(ROOT / "android/app/build/test-results/testDebugUnitTest")
    badging = sp.check_output([BT / "aapt.exe", "dump", "badging", DEBUG]).decode("utf-8", "replace")
    print(badging.splitlines()[0], counts, flush=True)
    require(badging.startswith(f"package: name='{PKG}' versionCode='72' versionName='3.3.0'"), "wrong QA package")
    run("signature", [BT / "apksigner.bat", "verify", "--verbose", DEBUG], env=env)
    run("alignment", [BT / "zipalign.exe", "-c", "-P", "16", "4", DEBUG])
    with zipfile.ZipFile(DEBUG) as apk:
        require(apk.testzip() is None, "corrupt debug APK")
        core = hashlib.sha256(apk.read(CORE)).hexdigest()
        require(core == digest(target / Path(CORE).name), "wrong APK core")
    dest = OUTPUT / "BoxForever-3.3.0-FEX-P0-debug.apk"
    shutil.copyfile(DEBUG, dest)
    record("qa-package.json", dict(package=PKG, tests=counts, core=core, apk=digest(dest), path=str(dest)))


def adb(*args):
    require(bool(SERIAL), "Set ANDROID_SERIAL to the test device before running device checks")
    return sp.check_output([*ADB, *args], timeout=30).decode("utf-8", "replace").strip()


def qa():
    import uuid
    require_rotate()
    require(adb("shell", "getconf PAGESIZE") == "4096", "real mmap suite needs a 4 KiB host")
    folder = "/data/local/tmp/bffex-" + uuid.uuid4().hex
    adb("shell", "mkdir", folder)
    tests = ["test_paging", "test_io_completion", "test_fg_budget", "test_hle_profile", "test_apu_output",
             "test_madagascar_state", "test_apu_stream", "test_xdvdfs"]
    try:
        for name in tests:
            adb("push", OUTPUT / "android-tests" / name, folder + "/" + name)
            args = " xdvdfs-XXXXXX" if name == "test_xdvdfs" else ""
            run("rotate-" + name, [*ADB, "shell", f"cd {folder} && chmod 700 {name} && ./{name}{args}"])
    finally:
        adb("shell", "rm", "-f", *(folder + "/" + name for name in tests))
        adb("shell", "rmdir", folder)


def require_rotate():
    require(adb("get-state") == "device" and adb("shell", "getprop ro.product.model").replace(" ", "_")
            == "RG_Rotate", "expected RG Rotate")


def package(full_qa=False):
    require_rotate()
    pkg = FULL_PKG if full_qa else PKG
    info = json.loads((OUTPUT / ("full-qa.json" if full_qa else "qa-package.json")).read_text())
    apk = FULL_APK if full_qa else OUTPUT / "BoxForever-3.3.0-FEX-P0-debug.apk"
    require(info["package"] == pkg and info["apk"] == digest(apk), "wrong APK")
    badging = sp.check_output([BT / "aapt.exe", "dump", "badging", apk]).decode("utf8", "replace")
    version = "3.3.0-FEX-P0-QA" if full_qa else "3.3.0"
    require(badging.startswith(f"package: name='{pkg}' versionCode='72' versionName='{version}'"),
            "unexpected package name")
    if full_qa:
        require("android.permission.RECORD_AUDIO" in badging, "missing voice manifest")
        release_gate(apk)
    if "package:" + pkg not in adb("shell", "pm list packages " + pkg).splitlines():
        run("install-full" if full_qa else "install", [*ADB, "install", "-R", apk], timeout=180)
    path = adb("shell", "pm path " + pkg).removeprefix("package:")
    require(path.startswith("/data/app/") and path.endswith("/base.apk") and pkg in path, "unexpected APK path")
    sha = adb("shell", "sha256sum", path).split()[0]
    require(info["apk"] == sha, "different QA install, refusing to replace it")
    print("Verified", pkg, sha, flush=True)


def provenance():
    libraries = json.loads((OUTPUT / "rc1.json").read_text())["libraries"]
    cache = TC / "gradle/caches/modules-2/files-2.1"
    result = {}
    strip = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
    for artifact in cache.rglob("*.aar"):
        with zipfile.ZipFile(artifact) as aar:
            for entry in aar.namelist():
                if not entry.startswith("jni/" + ABI + "/") or not entry.endswith(".so"):
                    continue
                key = "lib/" + entry[4:]
                if key not in libraries:
                    continue
                data = aar.read(entry)
                sha = hashlib.sha256(data).hexdigest()
                method = "aar"
                if sha != libraries[key]:
                    import tempfile
                    with tempfile.TemporaryDirectory(dir=OUTPUT) as tmp:
                        path = Path(tmp) / Path(entry).name
                        path.write_bytes(data)
                        sp.run([strip, "--strip-unneeded", path], check=True)
                        sha = digest(path)
                    method = "aar (stripped)"
                if sha == libraries[key]:
                    result.setdefault(key, []).append(dict(source=artifact.relative_to(cache).as_posix(),
                                                          method=method, artifact=digest(artifact)))
    shader = TC / "slang-jni" / ABI / "liblibrashader_capi.so"
    key = "lib/" + ABI + "/" + shader.name
    if digest(shader) == libraries[key]:
        result[key] = [dict(source=str(shader), method="prebuilt", artifact=digest(shader))]
    record("prebuilts.json", result)
    require(len(result) == 5, "unexpected set of prebuilt libraries")
    return result


def tree_digest(root):
    """Fingerprint relative names and exact bytes, independent of drive and mtime."""
    h = hashlib.sha256()
    count = 0
    for folder, dirs, names in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d != ".git")
        for name in sorted(names):
            if name == ".git":
                continue
            path = Path(folder) / name
            h.update(path.relative_to(root).as_posix().encode() + b"\0")
            h.update(bytes.fromhex(digest(path)))
            count += 1
    require(count > 0, f"empty dependency: {root}")
    return dict(files=count, sha256=h.hexdigest())


def inputs():
    channel, mbed, fg = extra_dirs()
    directories = {"libdatachannel": channel, "mbedtls": mbed.parents[2], "zerofg": fg,
                   "librashader-headers": TC / "librashader/include"}
    for dep in ("adrenotools", "SDL3", "glslang", "libslirp", "spirv_reflect", "vma", "volk"):
        directories[dep] = dependency_dir() / dep
    snapshot = {name: tree_digest(path) for name, path in directories.items()}
    snapshot["fex"] = git("rev-parse", "HEAD", repo=fex_dir())
    snapshot["clang"] = digest(NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe")
    snapshot["slang"] = digest(TC / "slang-jni" / ABI / "liblibrashader_capi.so")
    record("input-digests.json", snapshot)
    reference = json.loads(Path(__file__).with_name("manifest.json").read_text("utf8"))
    require(snapshot == reference, "external dependency drift, check input-digests.json")
    return snapshot


def sections(data):
    import struct
    require(data[:6] == b"\x7fELF\x02\x01", "expected ELF64 little endian")
    start = struct.unpack_from("<Q", data, 40)[0]
    entry, count, string_id = struct.unpack_from("<HHH", data, 58)
    headers = [struct.unpack_from("<IIQQQQ", data, start + entry * i) for i in range(count)]
    names = headers[string_id][4]
    return {data[names+i:data.index(b"\0", names+i)].decode(): hashlib.sha256(data[off:off+n]).hexdigest()
            for i, t, flags, va, off, n in headers if i and t != 8}


def compare():
    """Report archive identity separately from repeatability of a new source build."""
    check()
    prebuilts = provenance()
    digest_map = json.loads((OUTPUT / "rc1.json").read_text())["libraries"]
    results = {}
    with zipfile.ZipFile(APK) as archive:
        for name, old in digest_map.items():
            short = Path(name).name
            if name in prebuilts:
                results[short] = dict(archive=old, prebuilt=prebuilts[name])
                continue
            a, b = [OUTPUT / f"clean-{trial}-stripped" / short for trial in "ab"]
            first = sections(a.read_bytes())
            previous = sections(archive.read(name))
            results[short] = dict(archive=old, first=digest(a), second=digest(b),
                                  same_text=first[".text"] == previous[".text"])
    record("library-comparison.json", results)
    compiled = [r for r in results.values() if "first" in r]
    require(len(compiled) == 10, "missing build output")
    print("Rebuilt vs RC1, identical .text:", [n for n, r in results.items() if r.get("same_text")])
    print("Rebuilt vs RC1, different .text:", [n for n, r in results.items() if r.get("same_text") is False])
    print("Rebuilt vs RC1, identical files:", sum(r["first"] == r["archive"] for r in compiled))
    require(all(r["first"] == r["second"] for r in compiled), "native build differs across directories")
    print("10/10 native libraries reproduced. Five archived prebuilts matched local inputs.")


def core_features(path):
    reader = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe"
    lines = sp.check_output([reader, "--dyn-syms", "-d", "-W", path], text=True).splitlines()
    jni = "Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetFrameGeneration"
    return dict(zerofg=any("GLOBAL" in l and "UND" not in l and l.endswith(" " + jni) for l in lines),
                datachannel=any("(NEEDED)" in l and "[libdatachannel.so]" in l for l in lines),
                peer=any(" UND " in l and l.endswith(" rtcCreatePeerConnection") for l in lines))


def release_gate(path):
    import tempfile
    with tempfile.TemporaryDirectory(dir=OUTPUT) as tmp, zipfile.ZipFile(path) as apk:
        core = Path(tmp) / "libhakuxcore.so"
        core.write_bytes(apk.read(CORE))
        features = core_features(core)
        features["peer_library"] = "lib/" + ABI + "/libdatachannel.so" in apk.namelist()
        features["dex_method"] = any(b"nativeSetFrameGeneration" in apk.read(n)
                                     for n in apk.namelist() if n.endswith(".dex"))
        features["core_sha256"] = digest(core)
    print(path.name, features, flush=True)
    record(path.stem + "-features.json", features)
    require(all(features.values()), f"missing ZeroFG/Online native capabilities in {path.name}")


def feature_apk(full_qa=False):
    """Stage full native inputs in a separate tree for QA or unsigned release."""
    import tempfile
    verify_archive()
    tree = git("write-tree")
    meta = json.loads((OUTPUT / "p0-full-native-inputs.json").read_text())
    verify_core_inputs(meta, tree)
    env, command = gradle_command()
    folder = Path(tempfile.mkdtemp(prefix="fqa-" if full_qa else "r8-", dir=OUTPUT))
    source = folder / "source.zip"
    sp.run(["git", "archive", "--format=zip", "-o", source, tree, "android", "mods"], cwd=ROOT, check=True)
    with zipfile.ZipFile(source) as archive:
        archive.extractall(folder)
    android = folder / "android"
    require(not (android / "key.properties").exists(), "unexpected signing configuration")
    abi = android / "app/src/main/jniLibs" / ABI
    abi.mkdir(parents=True, exist_ok=True)
    outputs = json.loads((OUTPUT / "p0-full-native-libraries.json").read_text())
    require(len(outputs) == 10, "run Native first")
    for rel, sha in outputs.items():
        path = OUTPUT / "p0-full-native" / rel
        require(digest(path) == sha, f"changed native input {path.name}")
        shutil.copyfile(path, abi / path.name)
    require(all(core_features(abi / Path(CORE).name).values()), "core lacks ZeroFG or Online")
    label = "full-qa" if full_qa else "unsigned"
    variant = "Debug" if full_qa else "Release"
    flags = (["-PhakuxApplicationId=" + FULL_PKG.removesuffix(".debug"),
              "-PboxForeverCompactQa=true", "-PboxForeverFrameGenerationQa=true"]
             if full_qa else ["-PboxForeverOnlineProduction=true", "-PboxForeverFrameGenerationRelease=true"])
    run(label, [*command, *flags, "-PboxForeverOnlineVoice=true",
                "-PboxForeverOnlineOrigin=https://boxforever.net",
                "-PboxForeverSlangJniLibs=" + (TC / "slang-jni").as_posix(),
                f":app:test{variant}UnitTest", f":app:assemble{variant}"], cwd=android, env=env)
    built = android / "app/build"
    filename = "debug/app-debug.apk" if full_qa else "release/app-release-unsigned.apk"
    apk = built / "outputs/apk" / filename
    counts = test_counts(built / f"test-results/test{variant}UnitTest")
    run(label + "-alignment", [BT / "zipalign.exe", "-c", "-P", "16", "4", apk])
    if full_qa:
        run("full-signature", [BT / "apksigner.bat", "verify", "--verbose", apk], env=env)
        badging = sp.check_output([BT / "aapt.exe", "dump", "badging", apk]).decode("utf8", "replace")
        require(badging.startswith(f"package: name='{FULL_PKG}' versionCode='72' versionName='3.3.0-FEX-P0-QA'"),
                "unexpected full QA package")
        require("android.permission.RECORD_AUDIO" in badging, "missing voice manifest")
    release_gate(apk)
    with zipfile.ZipFile(apk) as archive:
        libraries = {p: hashlib.sha256(archive.read(p)).hexdigest() for p in archive.namelist()
                     if p.startswith("lib/") and p.endswith(".so")}
    baseline = json.loads((OUTPUT / "rc1.json").read_text())["libraries"]
    require(libraries.keys() == baseline.keys(), "unexpected packaged libraries")
    require(libraries[CORE] == outputs["libhakuxcore.so"], "wrong core")
    dest = FULL_APK if full_qa else OUTPUT / "BoxForever-3.3.0-FEX-P0-unsigned.apk"
    shutil.copyfile(apk, dest)
    record(label + ".json", dict(tree=tree, tests=counts, apk=digest(dest), libraries=libraries,
                                 package=FULL_PKG if full_qa else "io.github.wannamingo.boxforever"))
    print(counts, dest, flush=True)


def full():
    inputs()
    native(ROOT, "p0-full-")


def rejection_tests():
    env, command = gradle_command()
    qa = ["-PhakuxApplicationId=" + FULL_PKG.removesuffix(".debug"), "-PboxForeverFrameGenerationQa=true"]
    guard = "Full FEX QA requires ZeroFG, Online and voice"
    for feature, flags, expected in [
            ("full-no-voice", qa + ["-PboxForeverOnlineOrigin=https://boxforever.net"], guard),
            ("full-origin", qa + ["-PboxForeverOnlineVoice=true", "-PboxForeverOnlineOrigin=https://example.invalid"],
             guard),
            ("zerofg", ["-PboxForeverFrameGenerationRelease=true"], "nativeSetFrameGeneration missing"),
            ("online", ["-PboxForeverOnlineM0=true", "-PhakuxApplicationId=io.github.wannamingo.boxforever.onlinem0"],
             "a core built with HAKUX_ONLINE_M0")]:
        result = sp.run([*command, *flags, "help"], env=env, cwd=ROOT / "android",
                        stdout=sp.PIPE, stderr=sp.STDOUT, timeout=360)
        (OUTPUT / f"reject-{feature}.log").write_bytes(result.stdout)
        log = result.stdout.decode("utf8", "replace")
        require(result.returncode and expected in log, log[-1600:])
        print("PASS rejected incompatible " + feature + " configuration", flush=True)


def main():
    OUTPUT.mkdir(exist_ok=True, parents=True)
    if len(sys.argv) > 1 and sys.argv[1] == "Manpage":
        import gzip
        path = Path(sys.argv[3])
        require(sys.argv[2] == "-kf9n" and path.name == "FEX.1", "unexpected FEX gzip command")
        path.with_suffix(".1.gz").write_bytes(gzip.compress(path.read_bytes(), compresslevel=9, mtime=0))
        return
    commands = {
        "Check": check, "Inputs": inputs, "Repro": repro, "Compare": compare,
        "Native": full, "DebugCore": native, "Test": test, "App": app,
        "Qa": qa, "Reject": rejection_tests, "Unsigned": feature_apk, "Install": package,
        "FullQa": lambda: feature_apk(True), "InstallFull": lambda: package(True),
        "Gate": lambda: release_gate(Path(os.environ.get("BF_APK", APK))),
    }
    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit("Actions: " + ", ".join(commands))
    commands[sys.argv[1]]()


if __name__ == "__main__":
    main()
