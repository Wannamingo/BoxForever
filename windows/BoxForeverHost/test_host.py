import http.client
import json
from pathlib import Path
import runpy
import struct
import tempfile
from threading import Thread
import unittest
from unittest.mock import Mock

from library import DISK_MAGIC, catalog
from server import HostServer
from tailscale import port_in_use, signed_in


def disc_bytes(file_name=b"default.xbe", executable_magic=b"XBEH"):
    raw = bytearray(36 * 2048)
    at = 32 * 2048
    raw[at:at + len(DISK_MAGIC)] = DISK_MAGIC
    struct.pack_into("<II", raw, at + len(DISK_MAGIC), 33, 64)
    struct.pack_into("<HHIIBB", raw, 33 * 2048, 0, 0, 34, 512, 0, len(file_name))
    raw[33 * 2048 + 14:33 * 2048 + 14 + len(file_name)] = file_name
    raw[34 * 2048:34 * 2048 + 4] = executable_magic
    return bytes(raw)


class HostTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder = Path(temporary.name)
        self.path = self.folder / "Игра Xbox.xiso"
        self.disc = disc_bytes()
        self.path.write_bytes(self.disc)
        (self.folder / "Xbox 360.iso").write_bytes(disc_bytes(b"default.xex", b"XEX2"))
        (self.folder / "random.iso").write_bytes(b"sample")
        self.root, self.images = catalog(self.folder, {})
        self.image = next(iter(self.images.values()))
        self.server = HostServer(0)
        self.server.library = ("owner@example.test", self.root, self.images)
        Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def get(self, route, headers=None, owner="owner@example.test"):
        connection = http.client.HTTPConnection(*self.server.server_address, timeout=3)
        headers = dict(headers or {})
        if owner is not None:
            headers["Tailscale-User-Login"] = owner
        try:
            connection.request("GET", route, headers=headers)
            response = connection.getresponse()
            return response.status, response.headers, response.read()
        finally:
            connection.close()

    def test_owner_catalog_and_range(self):
        for owner in (None, "other@example.test"):
            self.assertEqual(self.get("/v1/catalog", owner=owner)[0], 403)
        status, _, body = self.get("/boxforever/v1/catalog", owner="OWNER@example.test")
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body), {"version": 1, "games": [self.image.public()]})
        route = f"/v1/images/{self.image.id}.xiso"
        self.assertEqual(self.get(route)[0], 416)
        self.assertEqual(self.get(route, {"Range": "bytes=0-1,4-5"})[0], 416)
        self.assertEqual(self.get("/v1/images/../game.xiso")[0], 404)
        for start, end in [(0, 0), (65000, 66539), (len(self.disc) - 7, len(self.disc) - 1)]:
            status, headers, body = self.get(route, {"Range": f"bytes={start}-{end}", "If-Range": self.image.etag})
            self.assertEqual(status, 206)
            self.assertEqual(headers["Content-Range"], f"bytes {start}-{end}/{len(self.disc)}")
            self.assertEqual(headers["ETag"], self.image.etag)
            self.assertEqual(body, self.disc[start:end + 1])

    def test_range_rejects_replaced_image(self):
        route = f"/v1/images/{self.image.id}.xiso"
        new_disc = self.disc[:-1] + b"X"
        self.path.write_bytes(new_disc)
        self.assertEqual(self.get(route, {"Range": "bytes=0-0"})[0], 412)
        root, images = catalog(self.folder, self.images)
        self.server.library = ("owner@example.test", root, images)
        self.assertEqual(self.get(route, {"Range": "bytes=0-0", "If-Range": self.image.etag})[0], 412)
        self.assertEqual(self.get(route, {"Range": "bytes=0-0"})[0], 206)
        self.server.library = None
        self.assertEqual(self.get(route, {"Range": "bytes=0-0"})[0], 503)

    def test_tailscale_state_and_existing_ports(self):
        state = {"BackendState": "Running", "Self": {"DNSName": "Xbox.Peer.ts.net.", "UserID": 19},
                 "User": {"19": {"LoginName": "owner@example.test"}}}
        self.assertEqual(signed_in(state), ("owner@example.test", "https://xbox.peer.ts.net:8443/boxforever"))
        self.assertIsNone(signed_in({"BackendState": "NeedsLogin"}))
        self.assertFalse(port_in_use({"Web": {"xbox.peer.ts.net:443": {}}}))
        self.assertTrue(port_in_use({"Foreground": {"session": {"TCP": {"8443": {}}}}}))
        self.assertTrue(port_in_use({"AllowFunnel": {"xbox.peer.ts.net:8443": True}}))


class FirstConnectionTest(unittest.TestCase):
    def test_https_approval_retries_after_the_first_serve_process_exits(self):
        window_class = runpy.run_path(str(Path(__file__).with_name("BoxForeverHost.pyw")))["Window"]
        window = window_class.__new__(window_class)
        window.signed_in = ("owner@example.test", "https://xbox.peer.ts.net:8443/boxforever")
        process = object()
        window.connection = process
        window.waiting_https = True
        window.route_ready = False
        window.enabled = True
        window.last_setup_error = False
        window.stop = Mock(side_effect=lambda: setattr(window, "connection", None))
        window.start = Mock()
        state = (Path("tailscale.exe"), window.signed_in, True)

        # A status response can report the approval before the first Serve process unwinds.
        window.apply_event("status", state, None)
        self.assertTrue(window.waiting_https)
        window.apply_event("serve-exit", (process, 1), None)
        window.stop.assert_called_once()
        self.assertFalse(window.last_setup_error)
        window.start.reset_mock()

        window.apply_event("status", state, None)
        self.assertFalse(window.waiting_https)
        window.start.assert_called_once()


if __name__ == "__main__":
    unittest.main()
