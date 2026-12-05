"""Connect the Windows host to the owner's Tailscale network."""

import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit

from server import LOCAL_PORT, PUBLIC_PATH, PUBLIC_PORT


DOWNLOAD_URL = "https://tailscale.com/download/windows"
LOCAL_TARGET = f"http://127.0.0.1:{LOCAL_PORT}"


def executable():
    root = Path(os.environ.get("ProgramW6432", os.environ["ProgramFiles"]))
    path = root / "Tailscale" / "tailscale.exe"
    return path if path.is_file() else None


def read_json(exe, *arguments):
    result = subprocess.run([exe, *arguments], capture_output=True, text=True, encoding="utf-8",
                            errors="replace", timeout=8, creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode or not result.stdout.strip():
        raise OSError(result.stderr.strip() or "Служба Tailscale не ответила.")
    return json.loads(result.stdout)


def signed_in(status):
    if status.get("BackendState") != "Running":
        return None
    device = status.get("Self") or {}
    node = device.get("DNSName", "").rstrip(".").lower()
    person = (status.get("User") or {}).get(str(device.get("UserID"))) or {}
    owner = person.get("LoginName")
    if not owner or device.get("Tags") or not re.fullmatch(r"[a-z0-9][a-z0-9.-]*\.ts\.net", node):
        raise OSError("Войдите в личную сеть Tailscale и включите MagicDNS для этого ПК.")
    return owner, f"https://{node}:{PUBLIC_PORT}{PUBLIC_PATH}"


def port_in_use(config):
    if not config:
        return False
    port = str(PUBLIC_PORT)
    return (port in (config.get("TCP") or {}) or
            any(entry.endswith(":" + port) for key in ("Web", "AllowFunnel") for entry in (config.get(key) or {})) or
            any(port_in_use(item) for item in (config.get("Foreground") or {}).values()))


def begin(exe, *arguments):
    return subprocess.Popen([exe, *arguments], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            stdin=subprocess.DEVNULL, text=True, encoding="utf-8", errors="replace",
                            creationflags=subprocess.CREATE_NO_WINDOW)


def serve(exe):
    if port_in_use(read_json(exe, "serve", "status", "--json")):
        raise OSError(f"Порт {PUBLIC_PORT} уже используется в Tailscale Serve.")
    # Foreground Serve is tied to this process. Closing Host removes its route automatically.
    return begin(exe, "serve", f"--https={PUBLIC_PORT}", f"--set-path={PUBLIC_PATH}", LOCAL_TARGET)


def login_link(line):
    for candidate in re.findall(r"https://[^\s<>\"']+", line):
        url = urlsplit(candidate)
        if url.netloc in {"login.tailscale.com", "controlplane.tailscale.com"}:
            return candidate
    return None
