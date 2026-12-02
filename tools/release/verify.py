"""Check a local Android build and its intended public release descriptor."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


REPOSITORY = "https://github.com/Wannamingo/BoxForever"
APPLICATION_ID = "io.github.wannamingo.boxforever"


def run(*args):
    return subprocess.check_output(args, text=True, encoding="utf-8").strip()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def gradle_value(gradle, property_name, pattern):
    # Accept the default after the legacy bridge branch or a direct assignment.
    branch = r"(?:if\s*\(boxForeverBridge\)\s+(?:\d+|\"[^\"]*\")\s+else\s+)?"
    match = re.search(rf"^\s*{property_name}\s*=\s*{branch}({pattern})\s*$", gradle, re.MULTILINE)
    require(match is not None, f"Cannot read the stable {property_name} from the tagged Gradle file")
    return match[1].strip('"')


def verify(args):
    release = json.loads(args.release_json.read_text(encoding="utf-8-sig"))
    version = args.version
    require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version), "Use a stable X.Y.Z version")
    tag = f"boxforever-v{version}"
    tagged = run("git", "rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}")
    built_from = run("git", "rev-parse", "--verify", f"{args.built_from}^{{commit}}")
    require(tagged == built_from, f"Build commit {built_from} differs from {tag} ({tagged})")
    gradle = run("git", "show", f"{tagged}:android/app/build.gradle.kts")
    require(gradle_value(gradle, "versionName", r'"[0-9]+\.[0-9]+\.[0-9]+"') == version,
            "Tagged Gradle versionName differs from the requested version")
    version_code = gradle_value(gradle, "versionCode", r"[1-9][0-9]*")
    require(f'"{APPLICATION_ID}"' in gradle, "Tagged Gradle file lacks the stable package ID")
    package = run(str(args.aapt), "dump", "badging", str(args.apk))
    expected = f"package: name='{APPLICATION_ID}' versionCode='{version_code}' versionName='{version}'"
    require(package.startswith(expected + " ") or package.splitlines()[0] == expected,
            "APK package, versionCode or versionName differs from the tag")
    require(not re.search(r"^application-debuggable\b", package, re.MULTILINE), "APK is debuggable")
    require(release.get("tag", release.get("tag_name")) == tag and release.get("prerelease") is False,
            "Release metadata points to a different tag or a prerelease")
    release_url = f"{REPOSITORY}/releases/tag/{tag}"
    require(release.get("url") == release_url or release.get("html_url") == release_url,
            "Release page URL differs from the canonical tag URL")
    filename = f"BoxForever-{version}-release.apk"
    require(args.apk.name == filename, "Local APK has a different filename")
    assets = [asset for asset in release["assets"] if asset["name"].endswith(".apk")]
    require(len(assets) == 1 and assets[0]["name"] == filename, "Release must contain exactly the expected stable APK")
    download = f"{REPOSITORY}/releases/download/{tag}/{filename}"
    asset = assets[0]
    require(asset["browser_download_url"] == download, "Release metadata has a different APK download URL")
    require(asset["size"] == args.apk.stat().st_size, "Release metadata APK size differs from the local file")
    with args.apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    require(asset["digest"] == f"sha256:{digest}", "Release metadata APK SHA-256 differs from the local file")
    for page in args.download_page:
        text = page.read_text(encoding="utf-8-sig")
        links = re.findall(r"https://github\.com/Wannamingo/BoxForever/releases/download/[^\s)\"<>]+\.apk", text)
        require(links and links[0] == download, f"Primary download link points to a different APK in {page}")
    print(f"Verified {tag} · code {version_code} · {APPLICATION_ID} · {tagged} · SHA-256 {digest}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("apk", type=Path)
    parser.add_argument("release_json", type=Path, help="Prepared canonical release URLs, asset sizes and SHA-256")
    parser.add_argument("--built-from", required=True, help="Commit recorded by the build before compilation")
    parser.add_argument("--aapt", required=True, type=Path, help="Android SDK build-tools aapt executable")
    parser.add_argument("--download-page", type=Path, action="append", default=[])
    try:
        verify(parser.parse_args())
    except (KeyError, ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release verification failed: {error}")
