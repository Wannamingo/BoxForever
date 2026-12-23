"""Loopback-only signaling fixture for the BoxForever M0 acceptance tests."""

import base64
import binascii
from contextlib import contextmanager
import http.client
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import secrets
from threading import Thread
import time


SDP_LIMIT = 32768
BODY_LIMIT = 45000
MEMBERS = ("offer", "answer")
HOST = "127.0.0.1"


class Room:
    def __init__(self, *, clock=time.monotonic):
        self.tokens = {role: secrets.token_urlsafe(32) for role in MEMBERS}
        self.descriptions = {}
        self.seen = {}
        self.clock = clock

    def contact(self, role, description):
        if description is not None:
            previous = self.descriptions.setdefault(role, description)
            if previous != description:
                raise ValueError("An offer or answer has already been published")
        now = self.clock()
        self.seen[role] = now
        peer = MEMBERS[1] if role == MEMBERS[0] else MEMBERS[0]
        return {
            "self": role,
            "members": [{"id": member, "online": member in self.seen and
                         now - self.seen[member] < 3} for member in self.seen],
            "peer_sdp": self.descriptions.get(peer),
        }


class RoomRequest(BaseHTTPRequestHandler):
    def log_message(self, _format, *args):
        pass  # The fixture does not log tokens or SDP.

    def setup(self):
        self.request.settimeout(3)
        super().setup()

    def reply(self, status, result):
        data = json.dumps(result, separators=(",", ":")).encode("ascii")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        if self.path != "/room":
            self.reply(404, {})
            return
        member = self.server.members.get(self.headers.get("Authorization"))
        if member is None:
            self.reply(401, {})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= BODY_LIMIT:
                raise ValueError("Invalid request length")
            body = json.loads(self.rfile.read(length))
            if not isinstance(body, dict) or set(body) - {"sdp"}:
                raise ValueError("Invalid request fields")
            description = body.get("sdp")
            if "sdp" in body:
                if not isinstance(description, str):
                    raise ValueError("Invalid description")
                decoded = base64.b64decode(description, validate=True)
                if not decoded.startswith(b"v=0") or len(decoded) >= SDP_LIMIT or b"\x00" in decoded:
                    raise ValueError("Invalid description")
                description = base64.b64encode(decoded).decode("ascii")
        except (ValueError, binascii.Error, OSError):
            self.reply(400, {})
            return
        room, role = member
        try:
            result = room.contact(role, description)
        except ValueError:
            self.reply(409, {})
            return
        self.reply(200, result)


@contextmanager
def serve(rooms, port=0):
    with HTTPServer((HOST, port), RoomRequest) as server:
        server.members = {f"Bearer {token}": (room, role)
                          for room in rooms for role, token in room.tokens.items()}
        worker = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
        worker.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            worker.join()


def contact(port, token, sdp=None):
    body = {} if sdp is None else {"sdp": base64.b64encode(sdp).decode("ascii")}
    connection = http.client.HTTPConnection(HOST, port, timeout=3)
    try:
        connection.request("POST", "/room", json.dumps(body),
                           {"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
        reply = connection.getresponse()
        if reply.status != 200:
            raise ValueError(f"Room request rejected ({reply.status})")
        result = json.loads(reply.read(BODY_LIMIT))
        if result["peer_sdp"] is not None:
            result["peer_sdp"] = base64.b64decode(result["peer_sdp"], validate=True)
        return result
    finally:
        connection.close()


def exchange(port, room, read_sdp, write_sdp):
    for role, peer in (MEMBERS, MEMBERS[::-1]):
        description = read_sdp(role)
        contact(port, room.tokens[role], description)
        remote = contact(port, room.tokens[peer])["peer_sdp"]
        if remote != description:
            raise RuntimeError("The description did not reach the assigned participant")
        write_sdp(peer, remote)
