"""Loopback backend for Tailscale Serve. Only the signed-in owner can read images."""

from email.header import decode_header, make_header
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import socket
import threading

from library import file_version, final_path, inside, open_image


LOCAL_PORT = 8765
PUBLIC_PORT = 8443
PUBLIC_PATH = "/boxforever"
MAX_RANGE = 1024 * 1024
CATALOG = "/v1/catalog"
IMAGE = re.compile(r"/v1/images/([0-9a-f]{32})\.xiso")
RANGE = re.compile(r"bytes=([0-9]{1,19})-([0-9]{1,19})")


class HostServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False
    request_queue_size = 16

    def __init__(self, port=LOCAL_PORT):
        self.library = None
        self.slots = threading.BoundedSemaphore(16)
        super().__init__(("127.0.0.1", port), Handler)

    def server_bind(self):
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()

    def get_request(self):
        sock, address = super().get_request()
        sock.settimeout(8)
        return sock, address

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()

    def handle_error(self, request, address):
        # A dropped network connection is expected during game streaming.
        pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format, *args):
        pass

    def do_GET(self):
        snapshot = self.server.library
        if snapshot is None:
            self.empty(503)
            return
        owner, boundary, images = snapshot
        identities = self.headers.get_all("Tailscale-User-Login", [])
        if len(identities) != 1 or not self.owns_request(identities[0], owner):
            self.close_connection = True
            self.empty(403)
            return
        if self.headers.get("Transfer-Encoding") or self.headers.get("Content-Length", "0") != "0":
            self.close_connection = True
            self.empty(400)
            return

        path = self.path.removeprefix(PUBLIC_PATH + "/")
        path = "/" + path if path != self.path else path
        if path == CATALOG:
            games = sorted(images.values(), key=lambda image: (image.name.casefold(), image.id))
            body = json.dumps({"version": 1, "games": [image.public() for image in games]}, ensure_ascii=False).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        match = IMAGE.fullmatch(path)
        image = images.get(match.group(1)) if match else None
        if image is None:
            self.empty(404)
            return
        self.send_range(boundary, image)

    def owns_request(self, header, owner):
        try:
            return str(make_header(decode_header(header))).casefold() == owner.casefold()
        except (ValueError, UnicodeError, LookupError):
            return False

    def empty(self, status, size=None):
        self.send_response(status)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", "0")
        if size is not None:
            self.send_header("Content-Range", f"bytes */{size}")
        self.end_headers()

    def send_range(self, boundary, image):
        match = RANGE.fullmatch(self.headers.get("Range", ""))
        if not match or len(self.headers.get_all("Range", [])) != 1:
            self.empty(416, image.size)
            return
        first, last = map(int, match.groups())
        count = last - first + 1
        if not 0 <= first <= last < image.size or count > MAX_RANGE:
            self.empty(416, image.size)
            return
        if self.headers.get("If-Range", image.etag) != image.etag:
            self.empty(412)
            return
        try:
            with open_image(image.path) as file:
                if not inside(final_path(file), boundary) or file_version(file)[1] != image.version:
                    self.empty(412)
                    return
                file.seek(first)
                payload = file.read(count)
        except OSError:
            self.empty(503)
            return
        if len(payload) != count:
            self.empty(412)
            return
        self.send_response(206)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Range", f"bytes {first}-{last}/{image.size}")
        self.send_header("Content-Length", str(count))
        self.send_header("ETag", image.etag)
        self.end_headers()
        self.wfile.write(payload)
