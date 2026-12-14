"""Exercise two native M0 rooms and a signaling outage on one Android device."""

import argparse
from pathlib import Path
from queue import Empty, Queue
import re
import shlex
import subprocess
import sys
from threading import Thread
import time
import uuid

from online_m0_room import MEMBERS, Room, contact, exchange, serve


def run(args):
    adb = [args.adb, "-s", args.serial]
    root = "/data/local/tmp/bf-m0-" + uuid.uuid4().hex
    native = f"{root}/online_m0_smoke"
    recovery = args.turn_recovery
    turn = sys.stdin.buffer.read(1024).strip(b"\r\n") if recovery else b""
    if recovery and (len(turn) >= 1024 or not re.fullmatch(rb"turn:[!-~]+", turn)):
        raise ValueError("The recovery test requires a private TURN URI on stdin")
    peers = {i: f"{root}/peer-{i}" for i in range(1, 3 if recovery else 5)}
    processes = {}
    readers = []
    output = Queue()
    routes = {}

    def shell(command, *, data=None, check=True):
        return subprocess.run(adb + ["shell", "-T", command], input=data, capture_output=True,
                              check=check, timeout=10)

    def gather(peer, *, retry=False):
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            path = f"{peers[peer]}/{'local.retry.sdp' if retry else 'local.sdp'}"
            reply = shell(f"test -f {path} && cat {path}", check=False)
            if reply.returncode == 0:
                return reply.stdout
            time.sleep(0.1)
        raise TimeoutError(f"Peer {peer} did not publish SDP")

    def write_sdp(peer, sdp, *, retry=False):
        path = f"{peers[peer]}/{'remote.retry.sdp' if retry else 'remote.sdp'}"
        shell(f"umask 077; cat > {path}.tmp && mv {path}.tmp {path}", data=sdp)

    def record(peer, stream):
        for line in stream:
            output.put((time.monotonic(), peer, line.rstrip()))

    def collect(samples, earliest, deadline, route="direct"):
        while time.monotonic() < deadline:
            try:
                timestamp, peer, line = output.get(timeout=0.2)
            except Empty:
                continue
            print(f"peer {peer}: {line}", flush=True)
            if line.startswith("hakuX-online-m0: route="):
                routes[peer] = line.split("=", 1)[1]
            match = re.fullmatch(r"sample elapsed_ms=\d+ peer=\d+ rx=(\d+) foreign=(\d+)", line)
            if not match or timestamp < earliest:
                continue
            received, foreign = map(int, match.groups())
            if foreign:
                raise RuntimeError(f"Peer {peer} received a foreign frame")
            if received:
                samples[peer].append(received)
            if (all(routes.get(peer) == route for peer in peers) and
                    all(len(values) >= 2 and values[-1] > values[0] for values in samples.values())):
                return
        raise TimeoutError(f"The native peers did not confirm advancing receive counters on {route}")

    def signal_peer(peer, signal):
        pid_path = f"{peers[peer]}/pid"
        shell(f'pid=$(cat {pid_path} 2>/dev/null); case "$pid" in ""|*[!0-9]*) exit 2;; esac; '
              f'tr "\\000" " " < "/proc/$pid/cmdline" | grep -qF {shlex.quote(native + " ")} '
              f'&& kill -{signal} "$pid"')

    def check_recovery():
        signal_peer(2, "STOP")
        try:
            start = time.monotonic()
            time.sleep(30)
        finally:
            signal_peer(2, "CONT")
        print(f"Direct peer resumed after {time.monotonic() - start:.3f}s", flush=True)
        checks = [f"test -f {path}/retry.request" for path in peers.values()]
        deadline = time.monotonic() + 8
        while shell(" || ".join(checks), check=False).returncode:
            if time.monotonic() >= deadline:
                raise TimeoutError("The original channel did not request recovery")
            time.sleep(0.25)
        # Match the order of the field controller. Recreate both channels only
        # after both peers have the policy for the new path.
        for directory in peers.values():
            shell(f"printf relay > {directory}/policy.tmp && mv {directory}/policy.tmp {directory}/policy")
        for directory in peers.values():
            shell(f"printf 1 > {directory}/retry.approved.tmp && mv {directory}/retry.approved.tmp {directory}/retry.approved")
        write_sdp(2, gather(1, retry=True), retry=True)
        write_sdp(1, gather(2, retry=True), retry=True)
        collect({peer: [] for peer in peers}, time.monotonic(), time.monotonic() + 12, route="relay")

    try:
        shell(f"umask 077; mkdir {root} && mkdir {' '.join(peers.values())}")
        subprocess.run(adb + ["push", str(args.binary), native], capture_output=True, check=True, timeout=40)
        shell(f"chmod 700 {native}")
        for peer, directory in peers.items():
            role = MEMBERS[(peer - 1) % 2]
            expected = peer + 1 if role == MEMBERS[0] else peer - 1
            policy = "auto" if recovery else "direct"
            shell(f"umask 077; printf %s {role} > {directory}/role && printf %s {policy} > {directory}/policy")
            if recovery:
                shell(f"umask 077; cat > {directory}/ice-server", data=turn)
            mode = " recovery" if recovery else ""
            command = f"echo $$ > {directory}/pid; exec {native} {directory} {peer} {expected}{mode}"
            process = subprocess.Popen(adb + ["shell", "-T", command], stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
            processes[peer] = process
            reader = Thread(target=record, args=(peer, process.stdout), daemon=True)
            reader.start()
            readers.append(reader)

        rooms = tuple(Room() for _ in range(len(peers) // 2))
        with serve(rooms) as port:
            for room, first in zip(rooms, (1, 3)):
                roles = dict(zip(MEMBERS, (first, first + 1)))
                exchange(port, room, lambda role: gather(roles[role]),
                         lambda role, sdp: write_sdp(roles[role], sdp))
            collect({peer: [] for peer in peers}, time.monotonic(), time.monotonic() + 8)

        if recovery:
            check_recovery()
        else:
            check_control_outage(rooms, port, peers, collect)

        if any(process.wait(timeout=45 if recovery else 23) for process in processes.values()):
            raise RuntimeError("At least one native peer rejected the smoke test")
        for reader in readers:
            reader.join(1)
        while not output.empty():
            _, peer, line = output.get_nowait()
            print(f"peer {peer}: {line}")
        result = ("both original processes received frames over TURN after the direct failure" if recovery else
                  "four peers received only assigned-room traffic through the control outage")
        print(f"PASS: {result}")
    finally:
        for peer, process in processes.items():
            if process.poll() is None:
                try:
                    signal_peer(peer, "TERM")
                except subprocess.CalledProcessError:
                    pass
                process.terminate()
                process.wait(timeout=5)
        names = ("pid", "role", "policy", "policy.tmp", "ice-server", "local.sdp", "local.sdp.tmp", "remote.sdp",
                 "remote.sdp.tmp", "used", "retry.request", "retry.approved", "retry.approved.tmp",
                 "local.retry.sdp", "local.retry.sdp.tmp", "remote.retry.sdp", "remote.retry.sdp.tmp")
        files = " ".join([native] + [f"{directory}/{name}" for directory in peers.values() for name in names])
        result = shell(f"rm -f -- {files}; rmdir {' '.join(peers.values())} {root}; test ! -e {root}", check=False)
        if result.returncode:
            raise RuntimeError(f"Smoke-test directory was not removed: {root}")


def check_control_outage(rooms, port, peers, collect):
    start = time.monotonic()
    print("CONTROL DOWN: loopback listener closed", flush=True)
    # Both rooms share this listener. One refusal verifies the interruption
    # without spending the outage on sequential Windows TCP retries.
    try:
        contact(port, rooms[0].tokens[MEMBERS[0]])
    except ConnectionRefusedError:
        pass
    else:
        raise RuntimeError("The control listener still accepted a connection")
    collect({peer: [] for peer in peers}, start, start + 5)
    time.sleep(max(0, 5 - (time.monotonic() - start)))

    with serve(rooms, port):
        for room in rooms:
            for role, token in room.tokens.items():
                if contact(port, token)["self"] != role:
                    raise RuntimeError("Participant identity changed after reconnect")
            members = contact(port, room.tokens["offer"])["members"]
            if len(members) != 2 or {member["id"] for member in members if member["online"]} != set(MEMBERS):
                raise RuntimeError("Room membership did not recover")
        print("CONTROL UP: both rooms recovered their original two members", flush=True)
        collect({peer: [] for peer in peers}, time.monotonic(), time.monotonic() + 6)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("serial")
    parser.add_argument("binary", type=Path)
    parser.add_argument("--turn-recovery", action="store_true", help="Test direct to TURN retry using a private URI on stdin")
    run(parser.parse_args())
