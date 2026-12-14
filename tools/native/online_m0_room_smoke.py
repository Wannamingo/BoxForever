"""Exercise two native M0 rooms and a signaling outage on one Android device."""

import argparse
from pathlib import Path
from queue import Empty, Queue
import re
import shlex
import subprocess
from threading import Thread
import time
import uuid

from online_m0_room import MEMBERS, Room, contact, exchange, serve


def run(args):
    adb = [args.adb, "-s", args.serial]
    root = "/data/local/tmp/bf-m0-" + uuid.uuid4().hex
    native = f"{root}/online_m0_smoke"
    peers = {i: f"{root}/peer-{i}" for i in range(1, 5)}
    processes = {}
    readers = []
    output = Queue()

    def shell(command, *, data=None, check=True):
        return subprocess.run(adb + ["shell", "-T", command], input=data, capture_output=True,
                              check=check, timeout=10)

    def gather(peer):
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            path = f"{peers[peer]}/local.sdp"
            reply = shell(f"test -f {path} && cat {path}", check=False)
            if reply.returncode == 0:
                return reply.stdout
            time.sleep(0.1)
        raise TimeoutError(f"Peer {peer} did not publish SDP")

    def record(peer, stream):
        for line in stream:
            output.put((time.monotonic(), peer, line.rstrip()))

    def collect(samples, earliest, deadline):
        while time.monotonic() < deadline:
            try:
                timestamp, peer, line = output.get(timeout=0.2)
            except Empty:
                continue
            print(f"peer {peer}: {line}", flush=True)
            match = re.fullmatch(r"sample elapsed_ms=\d+ peer=\d+ rx=(\d+) foreign=(\d+)", line)
            if not match or timestamp < earliest:
                continue
            received, foreign = map(int, match.groups())
            if foreign:
                raise RuntimeError(f"Peer {peer} received a foreign frame")
            if received:
                samples[peer].append(received)
            if all(len(values) >= 2 and values[-1] > values[0] for values in samples.values()):
                return
        raise TimeoutError("Four peers did not confirm advancing receive counters")

    try:
        shell(f"umask 077; mkdir {root} && mkdir {' '.join(peers.values())}")
        subprocess.run(adb + ["push", str(args.binary), native], capture_output=True, check=True, timeout=40)
        shell(f"chmod 700 {native}")
        for peer, directory in peers.items():
            role = MEMBERS[(peer - 1) % 2]
            expected = peer + 1 if role == MEMBERS[0] else peer - 1
            shell(f"umask 077; printf %s {role} > {directory}/role && printf %s direct > {directory}/policy")
            command = f"echo $$ > {directory}/pid; exec {native} {directory} {peer} {expected}"
            process = subprocess.Popen(adb + ["shell", "-T", command], stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
            processes[peer] = process
            reader = Thread(target=record, args=(peer, process.stdout), daemon=True)
            reader.start()
            readers.append(reader)

        rooms = (Room(), Room())
        with serve(rooms) as port:
            for room, first in zip(rooms, (1, 3)):
                roles = dict(zip(MEMBERS, (first, first + 1)))
                exchange(port, room, lambda role: gather(roles[role]),
                         lambda role, sdp: shell(f"umask 077; cat > {peers[roles[role]]}/remote.sdp.tmp && "
                                                 f"mv {peers[roles[role]]}/remote.sdp.tmp {peers[roles[role]]}/remote.sdp",
                                                 data=sdp))
            collect({peer: [] for peer in peers}, time.monotonic(), time.monotonic() + 8)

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

        if any(process.wait(timeout=23) for process in processes.values()):
            raise RuntimeError("At least one native peer rejected the isolation run")
        for reader in readers:
            reader.join(1)
        while not output.empty():
            _, peer, line = output.get_nowait()
            print(f"peer {peer}: {line}")
        print("PASS: four peers received only assigned-room traffic through the control outage")
    finally:
        for peer, process in processes.items():
            if process.poll() is None:
                pid_path = f"{peers[peer]}/pid"
                shell(f'pid=$(cat {pid_path} 2>/dev/null); case "$pid" in ""|*[!0-9]*) exit 0;; esac; '
                      f'tr "\\000" " " < "/proc/$pid/cmdline" | grep -qF {shlex.quote(native + " ")} '
                      '&& kill "$pid"', check=False)
                process.terminate()
                process.wait(timeout=5)
        names = ("pid", "role", "policy", "local.sdp", "local.sdp.tmp", "remote.sdp", "remote.sdp.tmp", "used")
        files = " ".join([native] + [f"{directory}/{name}" for directory in peers.values() for name in names])
        result = shell(f"rm -f -- {files}; rmdir {' '.join(peers.values())} {root}; test ! -e {root}", check=False)
        if result.returncode:
            raise RuntimeError(f"Smoke-test directory was not removed: {root}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("serial")
    parser.add_argument("binary", type=Path)
    run(parser.parse_args())
