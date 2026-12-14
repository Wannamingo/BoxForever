#!/usr/bin/env python3
"""Prepare and exchange private one-use System Link QA sessions over ADB."""

import argparse
import re
import subprocess
import sys
import time
import uuid
from pathlib import Path


PACKAGE = "io.github.wannamingo.boxforever.onlinem0.debug"
ROOT = "no_backup/online-m0"
SDP_LIMIT = 32768


def adb(adb_path, serial, *args, data=None, checked=True):
    return subprocess.run(
        [adb_path, "-s", serial, *args],
        input=data,
        capture_output=True,
        check=checked,
        timeout=10,
    )


def shell(adb_path, serial, command, data=None, checked=True):
    return adb(adb_path, serial, "shell", "-T", "run-as", PACKAGE, "sh", "-c",
               f"'{command}'", data=data, checked=checked)


def put(adb_path, serial, name, data):
    shell(adb_path, serial, f"umask 077; cat > {name}.tmp && mv {name}.tmp {name}", data)


def stage(args):
    ice_server = b""
    if args.ice_server_file:
        if args.ice_server_file == Path("-"):
            ice_server = sys.stdin.buffer.read(1024)
        else:
            with args.ice_server_file.open("rb") as source:
                ice_server = source.read(1024)
        ice_server = ice_server.strip(b"\r\n")
        if not (0 < len(ice_server) < 1024) or not re.fullmatch(rb"[!-~]+", ice_server):
            raise ValueError("ICE URI must be one line of printable ASCII without spaces")
    turn = ice_server.startswith(b"turn:")
    stun = ice_server.startswith(b"stun:")
    if ((ice_server and not (turn or stun)) or
            (args.policy == "relay" and not turn) or (args.policy == "direct" and turn)):
        raise ValueError("relay requires a TURN URI; direct allows only STUN or local ICE")

    session = uuid.uuid4().hex
    directory = f"{ROOT}/{session}"
    for serial, role in ((args.device_a, b"offer"), (args.device_b, b"answer")):
        shell(args.adb, serial, f"umask 077; mkdir -p {directory}")
        put(args.adb, serial, f"{directory}/role", role)
        put(args.adb, serial, f"{directory}/policy", args.policy.encode("ascii"))
        if ice_server:
            put(args.adb, serial, f"{directory}/ice-server", ice_server)
    for serial in (args.device_a, args.device_b):
        put(args.adb, serial, f"{ROOT}/active", session.encode("ascii"))
    print(session)


def read_sdp(args, serial, name):
    deadline = time.monotonic() + args.timeout
    while time.monotonic() < deadline:
        result = shell(args.adb, serial, f"test -f {name} || exit 3; cat {name}", checked=False)
        if result.returncode == 0:
            sdp = result.stdout
            if not (0 < len(sdp) < SDP_LIMIT and sdp.startswith(b"v=0")):
                raise ValueError("Unexpected local SDP format")
            return sdp
        if result.returncode != 3:
            raise OSError(f"{serial}: could not read local SDP from the QA package")
        time.sleep(0.25)
    raise TimeoutError(f"{serial}: local SDP did not become available")


def exchange(args, *, retry=False, transform=lambda sdp: sdp):
    directory = f"{ROOT}/{args.session}"
    local = f"{directory}/{'local.retry.sdp' if retry else 'local.sdp'}"
    remote = f"{directory}/{'remote.retry.sdp' if retry else 'remote.sdp'}"
    # The answerer gathers after receiving the offer. Keep SDP in memory.
    offer = read_sdp(args, args.device_a, local)
    put(args.adb, args.device_b, remote, transform(offer))
    answer = read_sdp(args, args.device_b, local)
    put(args.adb, args.device_a, remote, transform(answer))
    print("SDP exchanged. Confirm the selected route and bidirectional game traffic in logcat.")


def recover(args, *, transform=lambda sdp: sdp):
    directory = f"{ROOT}/{args.session}"
    peers = (args.device_a, args.device_b)

    def ready(name):
        present = False
        for serial in peers:
            check = shell(args.adb, serial,
                          f'test "$(cat {ROOT}/active 2>/dev/null)" = {args.session} || exit 4; '
                          f'test -f {directory}/{name} || exit 3', checked=False)
            if check.returncode not in (0, 3):
                raise OSError(f"{serial}: the original QA session is no longer active")
            present |= check.returncode == 0
        return present

    deadline = time.monotonic() + args.wait
    while time.monotonic() < deadline:
        if ready("retry.approved"):
            break
        if ready("retry.request"):
            # Avoid replacing a connection that would resume on its own.
            time.sleep(args.settle)
            if ready("retry.request"):
                break
        time.sleep(0.5)
    else:
        raise TimeoutError("No recovery request from the original QA peers")

    for serial in peers:
        put(args.adb, serial, f"{directory}/retry.approved", b"1")
    # A peer that accepted the marker will publish only the retry description.
    exchange(args, retry=True, transform=transform)


def disarm(args):
    directory = f"{ROOT}/{args.session}"
    for serial in (args.device_a, args.device_b):
        shell(args.adb, serial,
              f'if [ "$(cat {ROOT}/active 2>/dev/null)" = {args.session} ]; then rm -f {ROOT}/active; fi; '
              f'rm -f {directory}/role {directory}/policy {directory}/ice-server '
              f'{directory}/local.sdp {directory}/local.sdp.tmp {directory}/remote.sdp '
              f'{directory}/remote.sdp.tmp {directory}/used {directory}/retry.request '
              f'{directory}/retry.approved {directory}/retry.approved.tmp '
              f'{directory}/local.retry.sdp {directory}/local.retry.sdp.tmp '
              f'{directory}/remote.retry.sdp {directory}/remote.retry.sdp.tmp && rmdir {directory}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("device_a")
    parser.add_argument("device_b")
    commands = parser.add_subparsers(dest="command", required=True)
    prepare = commands.add_parser("stage")
    prepare.add_argument("--policy", choices=("direct", "auto", "relay"), default="direct")
    prepare.add_argument("--ice-server-file", type=Path, help="private URI file, or - for stdin")
    handshake = commands.add_parser("exchange")
    handshake.add_argument("session")
    handshake.add_argument("--timeout", type=int, default=45)
    reconnect = commands.add_parser("recover")
    reconnect.add_argument("session")
    reconnect.add_argument("--timeout", type=int, default=45)
    reconnect.add_argument("--wait", type=int, default=600)
    reconnect.add_argument("--settle", type=int, default=12, choices=range(3, 21), metavar="3..20")
    commands.add_parser("disarm").add_argument("session")
    args = parser.parse_args()
    if args.device_a == args.device_b:
        parser.error("Choose two different devices")
    if args.command != "stage" and not re.fullmatch(r"[0-9a-f]{32}", args.session):
        parser.error("Invalid session identifier")
    try:
        {"stage": stage, "exchange": exchange, "recover": recover, "disarm": disarm}[args.command](args)
    except subprocess.CalledProcessError:
        print("ADB command failed; check both device connections and the QA package.", file=sys.stderr)
        return 1
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
