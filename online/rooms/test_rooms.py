from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import base64
import hmac
from http.client import HTTPConnection
import json
from pathlib import Path
import sqlite3
import tempfile
from threading import Barrier, Thread
import unittest
from unittest.mock import patch
from urllib.parse import urlsplit
from wsgiref.simple_server import make_server

from .model import BUILD, LEASE_SECONDS, PROFILE, Rooms, TURN_SECONDS
from .server import ASSET_LINKS_PATH, LocalHTTPServer, QuietHandler, Service, association
from .voice import LiveKitVoice, VOICE_TOKEN_SECONDS


GAME = {"profileId": PROFILE["id"], "profileRevision": PROFILE["revision"], "build": BUILD}
OFFER = "v=0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\na=setup:actpass\r\n"
ANSWER = OFFER.replace("actpass", "active")
TURN_SECRET = b"test-turn-secret-only-not-for-a-deployment"


class RoomsTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.database = Path(self.directory.name) / "rooms.sqlite"
        self.now = 1800000000
        self.boot()
        self.addCleanup(self.shutdown)

    def boot(self, additional_profiles=()):
        self.rooms = Rooms(self.database, invite_key=b"test-invite-key-only-not-for-a-deployment",
                           origin="https://qa.example", turn_url="turn:relay.example:3478?transport=udp",
                           turn_secret=TURN_SECRET, clock=lambda: self.now, additional_profiles=additional_profiles)
        self.service = Service(self.rooms, "https://qa.example/install")
        self.server = make_server("127.0.0.1", 0, self.service,
                                  server_class=LocalHTTPServer, handler_class=QuietHandler)
        self.thread = Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        self.thread.start()

    def shutdown(self):
        self.server.shutdown()
        self.thread.join()
        self.server.server_close()
        self.rooms.close()

    def http(self, method, path, token=None, data=None, headers=None):
        conn = HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        headers = dict(headers or {})
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if isinstance(data, dict):
            data = json.dumps(data).encode()
            headers["Content-Type"] = "application/json"
        try:
            conn.request(method, path, data, headers)
            response = conn.getresponse()
            payload = response.read().decode()
            if payload and response.getheader("Content-Type").startswith("application/json"):
                payload = json.loads(payload)
            return response.status, payload, dict(response.getheaders())
        finally:
            conn.close()

    def call(self, method, path, token=None, data=None, status=200):
        actual, response, _ = self.http(method, path, token, data)
        self.assertEqual(status, actual, response)
        return response

    def player(self, name="Player"):
        return self.call("POST", "/v1/players", data={"name": name}, status=201)

    def create(self, player):
        return self.call("POST", "/v1/rooms", player["token"], GAME)["room"]

    def join(self, player, credential, status=200, game=GAME):
        return self.call("POST", "/v1/invites/join", player["token"], {**game, **credential}, status=status)

    def pair(self):
        owner, guest = self.player("Host"), self.player("Guest")
        room = self.create(owner)
        joined = self.join(guest, {"code": room["invite"]["code"]})["room"]
        return owner, guest, joined

    def test_catalog_and_invites_isolate_profiles_and_live_rooms_do_not_create_lan_transport(self):
        self.shutdown()
        profile = {**PROFILE, "id": "test-live-profile", "titleId": "12345678",
                   "title": "Synthetic Live test", "network": "xbox_live"}
        build = {**BUILD, "titleId": profile["titleId"], "titleUpdate": 2}
        game = {"profileId": profile["id"], "profileRevision": profile["revision"], "build": build}
        self.boot([{"profile": profile, "build": build}])
        self.rooms.public_catalog = True
        owner, guest = self.player("Owner"), self.player("Guest")
        public_profile = {**profile, "build": build}
        self.assertIn(public_profile, self.call("GET", "/v1/profiles")["profiles"])
        room = self.call("POST", "/v1/rooms/public", owner["token"],
                         {**game, "language": "any", "voiceExpected": False})["room"]
        self.assertEqual(public_profile, room["profile"])
        self.assertEqual([], self.call("POST", "/v1/rooms/catalog", guest["token"], GAME)["rooms"])
        cards = self.call("POST", "/v1/rooms/catalog", guest["token"], game)["rooms"]
        self.assertEqual([room["id"]], [card["id"] for card in cards])
        code = {"code": room["invite"]["code"]}
        self.assertEqual("incompatible_edition", self.join(guest, code, status=409)["error"])
        self.assertEqual(2, len(self.join(guest, code, game=game)["room"]["members"]))
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48)
        ticket = self.call("POST", f"/v1/rooms/{room['id']}/voice/token", guest["token"], {})
        self.assertEqual("wss://voice.example", ticket["url"])
        transport = self.call("POST", f"/v1/rooms/{room['id']}/transport/prepare", owner["token"],
                              {**game, "generation": room["generation"] + 1}, status=409)
        self.assertEqual("transport_not_applicable", transport["error"])

    def test_disc_bound_beta_rooms_require_matching_builds(self):
        self.shutdown()
        profile = {**PROFILE, "id": "beta-disc-12345678-system-link", "titleId": "12345678",
                   "title": "Synthetic beta test", "edition": "Beta", "network": "system_link"}
        entry = {"profile": profile, "build": None}
        self.boot([entry])
        self.rooms.public_catalog = True
        owner, guest = self.player("Owner"), self.player("Guest")
        base = {**BUILD, "titleId": profile["titleId"], "xbeRevision": 5, "titleUpdate": 2}
        game = {"profileId": profile["id"], "profileRevision": 1, "build": base}
        wrong = {**game, "build": {**base, "xbeSha256": "1" * 64}}
        self.assertNotIn(profile["id"], [p["id"] for p in self.call("GET", "/v1/profiles")["profiles"]])
        self.assertIn({**profile, "build": None}, self.call("GET", "/v1/profiles?betaDisc=1")["profiles"])
        room = self.call("POST", "/v1/rooms/public", owner["token"],
                         {**game, "language": "any", "voiceExpected": False})["room"]
        path = f"/v1/rooms/{room['id']}"
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", guest["token"], wrong)["rooms"], [])
        self.assertEqual(self.call("POST", path + "/join", guest["token"], wrong, 409)["error"], "incompatible_edition")
        code = {"code": room["invite"]["code"]}
        self.assertEqual(self.call("POST", "/v1/invites/preview", guest["token"], code)["profile"]["build"], base)
        self.assertEqual(self.join(guest, code, status=409, game=wrong)["error"], "incompatible_edition")
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", guest["token"],
                                  {**game, "includeUnavailable": True})["rooms"][0]["profile"]["build"], base)
        self.join(guest, code, game=game)
        self.shutdown()
        self.boot([entry])
        restored = self.call("GET", "/v1/rooms/current", guest["token"])["room"]
        self.assertEqual(restored["profile"]["build"], base)
        epoch = {"generation": restored["generation"]}
        self.assertEqual(self.call("POST", path + "/transport/prepare", guest["token"],
                                   {**wrong, **epoch}, 409)["error"], "incompatible_edition")
        transport = self.call("POST", path + "/transport/prepare", guest["token"], {**game, **epoch})
        self.assertEqual(transport["backend"], "libdatachannel")

    def test_public_catalog_filters_compatible_open_rooms_without_disclosing_invites(self):
        finder, private_host, public_host, voice_host = (self.player(name) for name in ("Finder", "Private", "Open", "Voice"))
        catalog = "/v1/rooms/catalog"
        create = "/v1/rooms/public"
        private = self.create(private_host)
        self.assertNotIn("catalog", self.call("GET", "/v1/profiles"))
        self.assertEqual(self.call("POST", catalog, finder["token"], GAME, 404)["error"], "catalog_disabled")
        self.rooms.public_catalog = True
        self.assertFalse(self.call("GET", "/v1/profiles")["catalog"]["voiceAvailable"])
        self.call("POST", create, voice_host["token"], {**GAME, "language": "ru", "voiceExpected": True}, 409)
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48)
        self.assertTrue(self.call("GET", "/v1/profiles")["catalog"]["voiceAvailable"])
        self.call("POST", catalog, data=GAME, status=401)
        prefs = {**GAME, "language": "en", "voiceExpected": False}
        self.call("POST", create, private_host["token"], prefs, 409)
        recovered = self.create(private_host)
        self.assertEqual((recovered["id"], recovered["visibility"], recovered["invite"]),
                         (private["id"], "private", private["invite"]))
        listed = self.call("POST", create, public_host["token"], prefs)["room"]
        self.assertEqual(listed["visibility"], "public")
        self.assertEqual(self.call("POST", create, public_host["token"], {**prefs, "language": "es"})["room"], listed)
        self.call("POST", create, voice_host["token"], {**prefs, "language": "ru", "voiceExpected": True})
        page = self.call("POST", catalog, finder["token"], {**GAME, "language": "en", "voice": "optional"})
        self.assertEqual(page, {"rooms": [{"id": listed["id"], "name": "Open’s room", "ownerName": "Open",
                          "players": 1, "capacity": 2, "language": "en", "voice": "optional"}], "more": False})
        self.assertEqual(self.call("POST", catalog, finder["token"], {**GAME, "voice": "expected"})["rooms"][0]["ownerName"], "Voice")
        self.assertEqual(self.call("POST", catalog, finder["token"], {**GAME, "language": "es"})["rooms"], [])
        with patch("online.rooms.model.CATALOG_LIMIT", 1):
            limited = self.call("POST", catalog, finder["token"], GAME)
            self.assertTrue(limited["more"])
            self.assertEqual(len(limited["rooms"]), 1)
        owned = self.call("POST", catalog, public_host["token"], GAME)["rooms"]
        self.assertNotIn(listed["id"], [card["id"] for card in owned])
        self.call("POST", catalog, finder["token"], {**GAME, "build": {**BUILD, "mods": ["test"]}}, 409)
        self.assertEqual(self.call("POST", f"/v1/rooms/{private['id']}/join", finder["token"], GAME, 404)["error"],
                         "public_room_unavailable")
        self.assertIsNone(self.call("GET", "/v1/rooms/current", finder["token"])["room"])

    def test_room_details_are_validated_and_saved_at_creation(self):
        self.rooms.public_catalog = True
        owner, finder = (self.player() for _ in range(2))
        catalog = "/v1/rooms/catalog"
        private_body = {**GAME, "name": "  Custom  ", "description": "First line\r\nSecond line"}
        self.assertTrue(self.call("GET", "/v1/profiles")["roomDetails"])
        self.assertEqual(self.call("POST", "/v1/rooms", owner["token"],
                         {**private_body, "description": "\x00"}, 400)["error"], "invalid_description")
        self.assertIsNone(self.call("GET", "/v1/rooms/current", owner["token"])["room"])
        room = self.call("POST", "/v1/rooms", owner["token"], private_body)["room"]
        self.assertEqual((room["customName"], room["description"]), ("Custom", "First line\nSecond line"))
        repeated = self.call("POST", "/v1/rooms", owner["token"], {**private_body, "description": "Different"})["room"]
        self.assertEqual(repeated, room)
        query = {**GAME, "includeUnavailable": True}
        self.assertEqual(self.call("POST", catalog, finder["token"], query)["rooms"], [])
        path = f"/v1/rooms/{room['id']}/settings"
        self.call("POST", path, owner["token"], {"name": "Renamed", "listed": True})
        card = self.call("POST", catalog, finder["token"], query)["rooms"][0]
        self.assertEqual((card["name"], card["description"], card["profile"]["id"]),
                         ("Renamed", "First line\nSecond line", PROFILE["id"]))
        self.assertIsNone(card["joinUnavailableReason"])
        cleared = self.call("POST", path, owner["token"], {"name": "Renamed", "description": None})["room"]
        self.assertIsNone(cleared["description"])

    def test_detailed_catalog_keeps_full_public_room_with_reason(self):
        self.rooms.public_catalog = True
        owner, guest, finder = (self.player() for _ in range(3))
        room = self.call("POST", "/v1/rooms/public", owner["token"],
                         {**GAME, "language": "any", "voiceExpected": False,
                          "name": "Race night", "description": "Bring a friend"})["room"]
        self.assertEqual((room["customName"], room["description"]), ("Race night", "Bring a friend"))
        path = f"/v1/rooms/{room['id']}"
        self.call("POST", path + "/join", guest["token"], GAME)
        catalog = "/v1/rooms/catalog"
        self.assertEqual(self.call("POST", catalog, finder["token"], GAME)["rooms"], [])
        query = {**GAME, "includeUnavailable": True}
        cards = self.call("POST", catalog, finder["token"], query)["rooms"]
        self.assertEqual([(card["players"], card["capacity"], card["joinUnavailableReason"]) for card in cards],
                         [(2, 2, "room_full")])
        self.assertEqual(self.call("POST", path + "/join", finder["token"], GAME, 409)["error"], "room_full")
        self.call("POST", path + "/leave", guest["token"], {}, 204)
        reopened = self.call("POST", catalog, finder["token"], query)["rooms"][0]
        self.assertIsNone(reopened["joinUnavailableReason"])

    def test_public_capacity_is_atomic_across_catalog_and_invitation_entry(self):
        self.rooms.public_catalog = True
        owner, a, b, spectator = (self.player() for _ in range(4))
        room = self.call("POST", "/v1/rooms/public", owner["token"],
                         {**GAME, "language": "any", "voiceExpected": False})["room"]
        path = f"/v1/rooms/{room['id']}/join"
        requests = ((path, a["token"], GAME),
                    ("/v1/invites/join", b["token"], {**GAME, "code": room["invite"]["code"]}))
        barrier = Barrier(2)

        def join(args):
            barrier.wait(timeout=3)
            return self.http("POST", *args)

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(join, requests))
        self.assertEqual(sorted(status for status, _, _ in results), [200, 409])
        self.assertEqual(next(body["error"] for status, body, _ in results if status == 409), "room_full")
        winner = (a, b)[next(i for i, result in enumerate(results) if result[0] == 200)]
        rejoined = self.call("POST", path, winner["token"], GAME)["room"]
        self.assertEqual(len(rejoined["members"]), 2)
        self.assertNotIn("invite", rejoined)
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", spectator["token"], GAME)["rooms"], [])
        self.call("POST", f"/v1/rooms/{room['id']}/leave", winner["token"], {}, 204)
        self.assertEqual(len(self.call("POST", "/v1/rooms/catalog", spectator["token"], GAME)["rooms"]), 1)

    def test_public_listing_respects_expiry_unlisting_and_owner_transfer(self):
        self.rooms.public_catalog = True
        owner, guest, finder = (self.player() for _ in range(3))
        settings = {**GAME, "language": "pt", "voiceExpected": False}
        room = self.call("POST", "/v1/rooms/public", owner["token"], settings)["room"]
        prefix = f"/v1/rooms/{room['id']}"
        self.call("POST", prefix + "/join", guest["token"], GAME)
        self.call("POST", prefix + "/unlist", guest["token"], {}, 403)
        self.now += LEASE_SECONDS - 1
        self.call("POST", prefix + "/heartbeat", guest["token"], {})
        self.now += 1
        restored = self.call("GET", "/v1/rooms/current", guest["token"])["room"]
        self.assertTrue(restored["isOwner"])
        self.assertEqual(restored["visibility"], "private")
        self.call("POST", prefix + "/join", finder["token"], GAME, 404)
        room = self.call("POST", "/v1/rooms/public", owner["token"], settings)["room"]
        prefix = f"/v1/rooms/{room['id']}"
        private = self.call("POST", prefix + "/unlist", owner["token"], {})["room"]
        self.assertEqual(private["invite"], room["invite"])
        self.call("POST", prefix + "/join", finder["token"], GAME, 404)
        self.join(finder, {"code": private["invite"]["code"]})
        self.call("POST", prefix + "/leave", finder["token"], {}, 204)
        self.call("POST", prefix + "/leave", owner["token"], {}, 204)
        expired = self.call("POST", "/v1/rooms/public", owner["token"], settings)["room"]
        self.now += LEASE_SECONDS
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", finder["token"], GAME)["rooms"], [])
        self.call("POST", f"/v1/rooms/{expired['id']}/join", finder["token"], GAME, 404)

    def test_catalog_rate_limit_returns_retry_after(self):
        self.rooms.public_catalog = True
        finder = self.player()
        with patch("online.rooms.server.time.monotonic", return_value=100.0):
            for _ in range(24):
                self.call("POST", "/v1/rooms/catalog", finder["token"], GAME)
            status, body, headers = self.http("POST", "/v1/rooms/catalog", finder["token"], GAME)
        self.assertEqual((status, body["error"], headers["Retry-After"]), (429, "rate_limited", "60"))

    def test_kick_revokes_membership_transport_and_voice_and_excludes_all_entry_paths(self):
        self.rooms.public_catalog = True
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48)
        owner, guest, replacement = (self.player(name) for name in ("Owner", "Guest", "Replacement"))
        room = self.call("POST", "/v1/rooms/public", owner["token"],
                         {**GAME, "language": "any", "voiceExpected": False})["room"]
        prefix = f"/v1/rooms/{room['id']}"
        old_invite = {"code": room["invite"]["code"]}
        joined = self.join(guest, old_invite)["room"]
        self.assertEqual(joined["selfId"], guest["player"]["id"])
        generation = joined["generation"]
        for player in (owner, guest):
            self.call("POST", prefix + "/transport/prepare", player["token"], {**GAME, "generation": generation})
            self.call("POST", prefix + "/voice/token", player["token"], {})
        self.call("POST", prefix + "/transport/sdp", owner["token"], {"generation": generation, "sdp": OFFER})
        self.call("POST", prefix + "/kick", guest["token"], {"playerId": owner["player"]["id"]}, 403)
        self.call("POST", prefix + "/kick", owner["token"], {"playerId": owner["player"]["id"]}, 400)
        target = {"playerId": guest["player"]["id"]}
        kicked = self.call("POST", prefix + "/kick", owner["token"], target)["room"]
        self.assertEqual(kicked["members"], [owner["player"]])
        self.assertGreater(kicked["generation"], generation)
        self.assertEqual(self.call("POST", prefix + "/kick", owner["token"], target)["room"], kicked)
        self.assertIsNone(self.call("GET", "/v1/rooms/current", guest["token"])["room"])
        self.call("POST", prefix + "/voice/token", guest["token"], {}, 403)
        self.assertEqual(len(self.rooms.voice_removals()), 1)
        self.assertEqual(self.rooms.db.execute("SELECT COUNT(*) FROM transport").fetchone()[0], 0)
        self.assertEqual(self.call("POST", "/v1/invites/preview", guest["token"], old_invite, 403)["error"], "admission_denied")
        self.assertEqual(self.join(guest, old_invite, 403)["error"], "admission_denied")
        self.assertEqual(self.call("POST", prefix + "/join", guest["token"], GAME, 403)["error"], "admission_denied")
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", guest["token"], GAME)["rooms"], [])
        self.assertEqual(len(self.call("POST", "/v1/rooms/catalog", replacement["token"], GAME)["rooms"]), 1)
        new_invite = self.call("POST", prefix + "/invite", owner["token"])["room"]["invite"]
        new_token = {"token": urlsplit(new_invite["url"]).path.rsplit("/", 1)[1]}
        self.assertEqual(self.join(guest, new_token, 403)["error"], "admission_denied")
        self.assertEqual(len(self.join(replacement, new_token)["room"]["members"]), 2)

    def test_guest_block_persists_hides_rooms_both_ways_and_only_caller_can_unblock(self):
        self.rooms.public_catalog = True
        owner, guest, unrelated = (self.player(name) for name in ("Owner", "Guest", "Other"))
        prefs = {**GAME, "language": "any", "voiceExpected": False}
        room = self.call("POST", "/v1/rooms/public", owner["token"], prefs)["room"]
        prefix = f"/v1/rooms/{room['id']}"
        target = {"playerId": owner["player"]["id"]}
        self.call("POST", prefix + "/block", unrelated["token"], target, 403)
        self.call("POST", prefix + "/join", guest["token"], GAME)
        self.assertIsNone(self.call("POST", prefix + "/block", guest["token"], target)["room"])
        self.assertIsNone(self.call("POST", prefix + "/block", guest["token"], target)["room"])
        self.assertEqual(self.create(owner)["members"], [owner["player"]])
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", guest["token"], GAME)["rooms"], [])
        self.assertEqual(self.join(guest, {"code": room["invite"]["code"]}, 403)["error"], "admission_denied")
        self.call("POST", prefix + "/leave", owner["token"], {}, 204)
        new_room = self.call("POST", "/v1/rooms/public", guest["token"], prefs)["room"]
        self.shutdown()
        self.boot()
        self.rooms.public_catalog = True
        blocks = "/v1/players/blocks"
        self.call("GET", blocks, status=401)
        self.assertEqual(self.call("GET", blocks, guest["token"])["players"], [owner["player"]])
        self.assertEqual(self.call("GET", blocks, owner["token"])["players"], [])
        self.call("DELETE", blocks + "/" + guest["player"]["id"], owner["token"], status=204)
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", owner["token"], GAME)["rooms"], [])
        self.assertEqual(self.join(owner, {"code": new_room["invite"]["code"]}, 403)["error"], "admission_denied")
        for _ in range(2):
            self.call("DELETE", blocks + "/" + owner["player"]["id"], guest["token"], status=204)
        self.assertEqual(self.call("GET", blocks, guest["token"])["players"], [])
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", owner["token"], GAME)["rooms"][0]["id"], new_room["id"])
        self.join(owner, {"code": new_room["invite"]["code"]})

    def test_owner_block_and_invite_revoke_keep_live_membership_rules_separate(self):
        owner, guest, joined = self.pair()
        prefix = f"/v1/rooms/{joined['id']}"
        active = self.create(owner)
        token = {"token": urlsplit(active["invite"]["url"]).path.rsplit("/", 1)[1]}
        self.call("DELETE", prefix + "/invite", guest["token"], status=403)
        revoked = self.call("DELETE", prefix + "/invite", owner["token"])["room"]
        self.assertIsNone(revoked["invite"])
        self.assertEqual((revoked["generation"], revoked["members"]), (active["generation"], active["members"]))
        self.call("GET", "/online/invite/" + token["token"], status=410)
        self.assertEqual(self.join(guest, {"code": active["invite"]["code"]}, 410)["error"], "invite_revoked")
        target = {"playerId": guest["player"]["id"]}
        with patch("online.rooms.model.MODERATION_LIMIT", 0):
            self.assertEqual(self.call("POST", prefix + "/block", owner["token"], target, 409)["error"], "moderation_limit")
        blocked = self.call("POST", prefix + "/block", owner["token"], target)["room"]
        self.assertEqual(blocked["members"], [owner["player"]])
        self.assertIsNone(self.call("GET", "/v1/rooms/current", guest["token"])["room"])
        invite = self.call("POST", prefix + "/invite", owner["token"])["room"]["invite"]
        self.assertEqual(self.join(guest, {"code": invite["code"]}, 403)["error"], "admission_denied")
        self.call("DELETE", "/v1/players/blocks/" + target["playerId"], owner["token"], status=204)
        self.join(guest, {"code": invite["code"]})

    def test_moderation_and_invite_management_have_independent_write_limits(self):
        owner, guest, joined = self.pair()
        path = f"/v1/rooms/{joined['id']}"
        target = {"playerId": guest["player"]["id"]}
        with patch("online.rooms.server.time.monotonic", return_value=200.0):
            for _ in range(16):
                self.call("POST", path + "/kick", owner["token"], target)
            status, body, headers = self.http("POST", path + "/kick", owner["token"], target)
            self.assertEqual((status, body["error"], headers["Retry-After"]), (429, "rate_limited", "60"))
            for _ in range(10):
                self.call("DELETE", path + "/invite", owner["token"])
            self.assertEqual(self.call("POST", path + "/invite", owner["token"], status=429)["error"], "rate_limited")

    def test_room_readiness_is_independent_of_signaling_and_resets_after_rejoin(self):
        owner, guest, joined = self.pair()
        stranger = self.player("Stranger")
        path = f"/v1/rooms/{joined['id']}"
        self.assertEqual(joined["readyPlayers"], [])
        self.call("POST", path + "/ready", stranger["token"], {"ready": True}, 403)
        self.call("POST", path + "/ready", guest["token"], {"ready": 1}, 400)
        ready = self.call("POST", path + "/ready", guest["token"], {"ready": True})["room"]
        self.assertEqual((ready["readyPlayers"], ready["generation"]),
                         ([guest["player"]["id"]], joined["generation"]))
        self.call("POST", path + "/transport/prepare", owner["token"],
                  {**GAME, "generation": ready["generation"], "newLaunch": True, "runId": "a" * 32})
        self.assertCountEqual(self.create(owner)["readyPlayers"], (owner["player"]["id"], guest["player"]["id"]))
        idle = self.call("POST", path + "/ready", guest["token"], {"ready": False})["room"]
        self.assertEqual(idle["readyPlayers"], [owner["player"]["id"]])
        self.call("POST", path + "/ready", guest["token"], {"ready": True})
        self.call("POST", path + "/leave", guest["token"], {}, 204)
        invite = self.create(owner)["invite"]
        self.assertEqual(self.join(guest, {"code": invite["code"]})["room"]["readyPlayers"], [owner["player"]["id"]])

    def test_owner_can_explicitly_rename_and_list_room_and_members_can_rename_themselves(self):
        owner, guest, joined = self.pair()
        stranger = self.player("Stranger")
        path = f"/v1/rooms/{joined['id']}"
        self.assertEqual(self.call("GET", "/v1/players/self", owner["token"])["player"], owner["player"])
        self.call("POST", "/v1/players/self", guest["token"], {"name": "\u2067Hidden"}, 400)
        renamed = self.call("POST", "/v1/players/self", guest["token"], {"name": "  Новый ник  "})
        self.assertEqual(renamed["player"], {"id": guest["player"]["id"], "name": "Новый ник"})
        self.assertEqual(renamed["room"]["generation"], joined["generation"])
        self.assertEqual(self.call("POST", path + "/settings", guest["token"], {"name": "Other"}, 403)["error"],
                         "owner_required")
        room = self.call("POST", path + "/settings", owner["token"], {"name": "Evening Halo"})["room"]
        self.assertEqual((room["customName"], room["visibility"], room["generation"]),
                         ("Evening Halo", "private", joined["generation"]))
        self.call("POST", path + "/settings", owner["token"], {"name": "Evening Halo", "listed": True}, 404)
        self.rooms.public_catalog = True
        self.call("POST", path + "/leave", guest["token"], {}, 204)
        self.call("POST", path + "/settings", owner["token"], {"name": "Evening Halo", "listed": True})
        listed = self.call("POST", "/v1/rooms/catalog", stranger["token"], GAME)["rooms"]
        self.assertEqual([(card["id"], card["name"]) for card in listed], [(room["id"], "Evening Halo")])
        reset = self.call("POST", path + "/settings", owner["token"], {"name": None, "listed": False})["room"]
        self.assertEqual((reset["customName"], reset["visibility"]), (None, "private"))
        self.assertEqual(reset["invite"], room["invite"])

    def test_friends_are_mutual_and_room_invites_are_targeted(self):
        host, guest, outsider = self.player("Same nick"), self.player("Same nick"), self.player("Outsider")
        def social(player, action, data=None, status=200):
            return self.call("POST", "/v1/friends/" + action, player["token"], data or {}, status)
        host_code = social(host, "enroll", {"deviceKey": "A" * 43})["code"]
        guest_code = social(guest, "enroll", {"deviceKey": "B" * 43})["code"]
        social(outsider, "enroll", {"deviceKey": "C" * 43})
        self.assertNotEqual(host_code, guest_code)
        self.assertEqual([], social(outsider, "state")["players"])
        room = self.create(host)
        offer = {"playerId": guest["player"]["id"], "roomId": room["id"]}
        social(host, "invite", offer, 404)
        social(host, "request", {"code": guest_code})
        pending = social(guest, "state")["players"][0]
        self.assertEqual((pending["relation"], pending["presence"]), ("incoming", "offline"))
        self.assertEqual(social(host, "request", {"code": guest_code})["players"][0]["relation"], "outgoing")
        social(host, "accept", {"playerId": guest["player"]["id"]}, 404)
        received = social(guest, "accept", {"playerId": host["player"]["id"]})["players"][0]
        self.assertEqual((received["relation"], received["presence"]), ("friend", "in_room"))
        social(guest, "state", {"showPresence": False})
        self.assertEqual(social(host, "state")["players"][0]["presence"], "offline")
        social(guest, "state", {"showPresence": True})
        self.assertEqual(social(host, "state")["players"][0]["presence"], "online")
        self.now += 76
        self.assertEqual(social(host, "state")["players"][0]["presence"], "offline")

        self.assertTrue(social(host, "invite", offer)["sent"])
        invite = social(guest, "state")["invites"][0]
        self.assertEqual((invite["senderName"], invite["profile"]["title"]), ("Same nick", "Halo 2"))
        self.assertNotIn("code", invite)
        self.assertFalse(social(outsider, "state")["invites"])
        social(outsider, "join", {**GAME, "inviteId": invite["id"]}, 404)
        wrong = {**GAME, "build": {**BUILD, "xbeSha256": "0"*64}}
        social(guest, "join", {**wrong, "inviteId": invite["id"]}, 409)
        self.assertEqual(social(guest, "join", {**GAME, "inviteId": invite["id"]})["room"]["id"], room["id"])
        self.assertEqual(social(guest, "join", {**GAME, "inviteId": invite["id"]})["room"]["id"], room["id"])
        self.assertFalse(social(guest, "state")["invites"])
        self.call("POST", f"/v1/rooms/{room['id']}/block", host["token"], {"playerId": guest["player"]["id"]})
        self.assertFalse(social(guest, "state")["players"])
        social(guest, "request", {"code": host_code}, 404)
        social(guest, "join", {**GAME, "inviteId": invite["id"]}, 404)

    def test_friends_identity_survives_expiry_restart_and_reinstallation(self):
        from .model import SESSION_SECONDS
        player, friend = self.player("Original nick"), self.player("Friend")
        def endpoint(action, token=None, data=None, status=200):
            return self.call("POST", "/v1/friends/" + action, token, data or {}, status)
        device_key = "A" * 43
        code = endpoint("enroll", player["token"], {"deviceKey": device_key})["code"]
        friend_code = endpoint("enroll", friend["token"], {"deviceKey": "B" * 43})["code"]
        endpoint("request", player["token"], {"code": friend_code})
        endpoint("accept", friend["token"], {"playerId": player["player"]["id"]})
        previous_key = endpoint("recovery-key", player["token"])["recoveryKey"]
        recovery_key = endpoint("recovery-key", player["token"])["recoveryKey"]
        endpoint("restore", data={"recoveryKey": previous_key, "deviceKey": "C" * 43}, status=401)
        self.shutdown()
        self.now += SESSION_SECONDS + 1
        self.boot()
        endpoint("state", player["token"], status=401)
        renewed = endpoint("renew", data={"deviceKey": device_key})["token"]
        self.assertEqual(self.call("GET", "/v1/players/self", renewed)["player"], player["player"])
        restored = endpoint("restore", data={"recoveryKey": recovery_key, "deviceKey": "D" * 43})["token"]
        endpoint("state", renewed, status=401)
        endpoint("renew", data={"deviceKey": device_key}, status=401)
        endpoint("restore", data={"recoveryKey": recovery_key, "deviceKey": "E" * 43}, status=401)
        snapshot = endpoint("state", restored)
        self.assertEqual((snapshot["name"], snapshot["code"]), ("Original nick", code))
        self.assertEqual([(peer["name"], peer["relation"]) for peer in snapshot["players"]], [("Friend", "friend")])
        self.assertEqual(self.call("GET", "/v1/players/self", restored)["player"]["id"], player["player"]["id"])

    def test_room_password_is_checked_at_both_entry_points(self):
        self.rooms.public_catalog = True
        owner, guest, outsider = (self.player(name) for name in ("Owner", "Guest", "Other"))
        password = "fixed test passphrase"
        public = {**GAME, "language": "any", "voiceExpected": False, "password": password,
                  "region": "europe", "discord": "https://discord.gg/example"}
        invalid = {**public, "discord": "https://discord.gg.example/invite"}
        self.assertEqual(self.call("POST", "/v1/rooms/public", owner["token"], invalid, 400)["error"],
                         "invalid_room_discord")
        room = self.call("POST", "/v1/rooms/public", owner["token"], public)["room"]
        path = f"/v1/rooms/{room['id']}"
        code = {"code": room["invite"]["code"]}
        self.assertEqual([], self.call("POST", "/v1/rooms/catalog", guest["token"], GAME)["rooms"])
        cards = self.call("POST", "/v1/rooms/catalog", guest["token"],
                          {**GAME, "includeUnavailable": True, "supportsRoomPasswords": True})["rooms"]
        self.assertEqual(len(cards), 1)
        self.assertEqual((cards[0]["region"], cards[0]["discord"], cards[0]["requiresPassword"]),
                         ("europe", public["discord"], True))
        self.assertNotIn(password, json.dumps([room, *cards]))
        with closing(sqlite3.connect(self.database)) as db:
            salt, digest = db.execute("SELECT salt, digest FROM room_passwords").fetchone()
        self.assertEqual((len(salt), len(digest)), (16, 32))
        self.assertNotEqual(digest, password.encode())

        self.assertTrue(self.call("POST", "/v1/invites/preview", guest["token"], code)["requiresPassword"])
        for endpoint, body in ((path + "/join", GAME), ("/v1/invites/join", {**GAME, **code})):
            self.assertEqual(self.call("POST", endpoint, guest["token"], body, 403)["error"],
                             "room_password_required")
            self.assertEqual(self.call("POST", endpoint, guest["token"], {**body, "password": "wrong"}, 403)["error"],
                             "room_password_incorrect")
            joined = self.call("POST", endpoint, guest["token"], {**body, "password": password})["room"]
            self.assertEqual(len(joined["members"]), 2)
            self.assertEqual(self.call("POST", endpoint, guest["token"], body)["room"]["id"], room["id"])
            self.call("POST", path + "/leave", guest["token"], status=204)
        self.assertIsNone(self.call("GET", "/v1/rooms/current", outsider["token"])["room"])

    def test_capacity_on_create_is_optional_and_respects_service_limit(self):
        owner, other, viewer = (self.player(name) for name in ("Owner", "Second owner", "Viewer"))
        public = {**GAME, "language": "any", "voiceExpected": False, "capacity": 4}
        self.rooms.public_catalog = True
        self.assertEqual(self.call("POST", "/v1/rooms/public", owner["token"], public, 400)["error"],
                         "invalid_capacity")
        self.rooms.max_capacity = 4
        room = self.call("POST", "/v1/rooms/public", owner["token"], public)["room"]
        self.assertEqual(room["profile"]["capacity"], 4)
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", viewer["token"], GAME)["rooms"][0]["capacity"], 4)
        self.assertEqual(self.create(owner)["profile"]["capacity"], 4)
        self.assertEqual(self.call("POST", "/v1/rooms", other["token"], {**GAME, "capacity": 3})["room"]
                         ["profile"]["capacity"], 3)

    def test_four_member_room_routes_only_the_requested_peer_description(self):
        self.rooms.max_capacity = 4
        self.rooms.public_catalog = True
        owner, b, c, d, outsider = (self.player(name) for name in ("Owner", "B", "C", "D", "Other"))
        room = self.create(owner)
        path = f"/v1/rooms/{room['id']}"
        self.assertEqual(room["profile"]["capacity"], 2)
        room = self.call("POST", path + "/settings", owner["token"],
                         {"name": None, "listed": True, "capacity": 4})["room"]
        self.assertEqual(room["profile"]["capacity"], 4)
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", outsider["token"], GAME)["rooms"][0]["capacity"], 4)
        for guest in (b, c, d):
            room = self.call("POST", path + "/join", guest["token"], GAME)["room"]
        self.call("POST", path + "/settings", owner["token"], {"name": None, "capacity": 3}, 409)
        self.call("POST", path + "/join", outsider["token"], GAME, 409)
        generation = room["generation"]
        participants = sorted((owner, b, c, d), key=lambda player: player["player"]["id"])
        for current in participants:
            response = self.call("POST", path + "/transport/prepare", current["token"], {**GAME, "generation": generation})
            friends = [p["player"]["id"] for p in participants if p != current]
            self.assertEqual(response["peers"], [
                {"id": peer, "role": "offer" if current["player"]["id"] < peer else "answer"} for peer in friends
            ])
        self.call("GET", f"{path}/transport/sdp?generation={generation}", owner["token"], status=409)

        def edge(peer):
            return f"{path}/transport/peers/{peer['player']['id']}/sdp"

        a, b, c, _ = participants
        self.call("POST", edge(a), b["token"], {"generation": generation, "sdp": ANSWER}, 409)
        self.call("POST", edge(b), a["token"], {"generation": generation, "sdp": OFFER})
        self.assertEqual(self.call("GET", f"{edge(a)}?generation={generation}", b["token"])["sdp"], OFFER)
        self.assertIsNone(self.call("GET", f"{edge(a)}?generation={generation}", c["token"])["sdp"])
        self.call("GET", f"{edge(a)}?generation={generation}", outsider["token"], status=403)
        self.call("POST", edge(a), b["token"], {"generation": generation, "sdp": ANSWER})
        self.assertEqual(self.call("GET", f"{edge(b)}?generation={generation}", a["token"])["sdp"], ANSWER)
        self.call("POST", path + "/leave", c["token"], {}, 204)
        self.call("GET", f"{edge(b)}?generation={generation}", a["token"], status=409)
        self.assertEqual(self.rooms.db.execute("SELECT COUNT(*) FROM peer_descriptions").fetchone()[0], 0)

    def test_existing_m1_database_adds_catalog_without_listing_private_rooms(self):
        owner, observer = self.player(), self.player()
        original = self.create(owner)
        self.shutdown()
        with closing(sqlite3.connect(self.database)) as db:
            db.execute("DROP TABLE public_rooms")
            self.assertEqual(db.execute("PRAGMA user_version").fetchone()[0], 1)
        self.boot()
        self.rooms.public_catalog = True
        restored = self.call("GET", "/v1/rooms/current", owner["token"])["room"]
        self.assertEqual((restored["id"], restored["visibility"], restored["invite"]),
                         (original["id"], "private", original["invite"]))
        self.assertEqual(self.call("POST", "/v1/rooms/catalog", observer["token"], GAME)["rooms"], [])

    def test_create_idempotent_and_preview_does_not_consume_invite(self):
        automatic = self.call("POST", "/v1/players", status=201)
        self.assertRegex(automatic["player"]["name"], r"^Player [0-9]{4}$")
        owner = self.player("<script> & игрок")
        barrier = Barrier(6)

        def create(_):
            barrier.wait(timeout=3)
            return self.create(owner)

        with ThreadPoolExecutor(max_workers=6) as pool:
            results = list(pool.map(create, range(6)))
        room = results[0]
        self.assertTrue(all(result == room for result in results))
        self.assertEqual(room["visibility"], "private")
        self.assertEqual(room["profile"]["capacity"], 2)
        self.assertRegex(room["invite"]["code"], r"^[A-Z0-9]{4}-[A-Z0-9]{4}$")
        path = urlsplit(room["invite"]["url"]).path
        status, preview, headers = self.http("GET", path, headers={"Accept-Language": "ru-RU"})
        self.assertEqual(status, 200)
        self.assertIn("Код приглашения", preview)
        self.assertIn("&lt;script&gt; &amp; игрок", preview)
        self.assertNotIn("<script>", preview)
        self.assertEqual(headers["Referrer-Policy"], "no-referrer")
        self.assertEqual(headers["Cache-Control"], "no-store")
        self.assertEqual(self.http("HEAD", path)[1], "")
        self.assertEqual(len(self.call("GET", "/v1/rooms/current", owner["token"])["room"]["members"]), 1)
        guest = self.player()
        token = path.rsplit("/", 1)[-1]
        joined = self.join(guest, {"token": token})["room"]
        self.assertNotIn("invite", joined)
        self.assertEqual(len(joined["members"]), 2)
        self.assertEqual(self.join(guest, {"token": token})["room"], joined)
        self.assertEqual(self.call("GET", "/v1/rooms/current", status=401)["error"], "authentication_required")

    def test_asset_links_serves_only_the_configured_https_app_and_signing_certificate(self):
        package = "io.github.wannamingo.boxforever.onlinem1.debug"
        fingerprint = "8a" * 32
        canonical = ":".join(["8A"] * 32)
        self.call("GET", ASSET_LINKS_PATH, status=404)
        self.service.asset_links = association("https://qa.example", package, [fingerprint, canonical])
        payload = [{"relation": ["delegate_permission/common.handle_all_urls"], "target": {
            "namespace": "android_app", "package_name": package, "sha256_cert_fingerprints": [canonical]}}]
        status, response, headers = self.http("GET", ASSET_LINKS_PATH)
        self.assertEqual((status, response), (200, payload))
        self.assertTrue(headers["Content-Type"].startswith("application/json"))
        self.assertNotIn("Location", headers)
        self.assertEqual(self.http("HEAD", ASSET_LINKS_PATH)[:2], (200, ""))
        self.call("POST", ASSET_LINKS_PATH, status=405)
        self.call("GET", ASSET_LINKS_PATH + "/", status=404)
        for origin, target, certs in (
            ("http://127.0.0.1:8787", package, [fingerprint]),
            ("https://qa.example:8443", package, [fingerprint]),
            ("https://qa.example", package, []),
            ("https://qa.example", None, [fingerprint]),
            ("https://qa.example", "bad package", [fingerprint]),
            ("https://qa.example", package, ["8A8A"]),
        ):
            with self.subTest(origin=origin, package=target, fingerprints=certs), self.assertRaises(ValueError):
                association(origin, target, certs)

    def test_invite_admission_is_atomic_and_id_alone_is_insufficient(self):
        owner, a, b = [self.player() for _ in range(3)]
        room = self.create(owner)
        barrier = Barrier(2)

        def admission(player):
            barrier.wait(timeout=3)
            return self.http("POST", "/v1/invites/join", player["token"], {**GAME, "code": room["invite"]["code"]})

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(admission, (a, b)))
        self.assertEqual(sorted(status for status, _, _ in results), [200, 409])
        self.assertEqual(next(body["error"] for status, body, _ in results if status == 409), "room_full")
        self.assertEqual(self.join(self.player(), {"inviteId": room["id"]}, status=400)["error"], "invalid_request")

    def test_build_and_existing_membership_are_enforced(self):
        owner, outsider = self.player(), self.player()
        room = self.create(owner)
        credential = {"code": room["invite"]["code"].lower().replace("-", "")}
        other_title = {**GAME, "build": {**BUILD, "titleId": "4D530001"}}
        modified = {**GAME, "build": {**BUILD, "mods": ["60fps"]}}
        updated = {**GAME, "build": {**BUILD, "titleUpdate": 4}}
        self.assertEqual(self.join(outsider, credential, status=409, game=other_title)["error"], "incompatible_edition")
        self.assertEqual(self.join(outsider, credential, status=409, game=modified)["error"], "incompatible_mods")
        self.assertEqual(self.join(outsider, credential, status=409, game=updated)["error"], "incompatible_title_update")
        self.create(outsider)
        self.assertEqual(self.join(outsider, credential, status=409)["error"], "already_in_other_room")
        self.assertEqual(len(self.create(owner)["members"]), 1)

    def test_rotation_revocation_and_expiry_apply_to_link_and_code(self):
        owner, guest = self.player(), self.player()
        with patch("online.rooms.model.INVITE_SECONDS", 60):
            room = self.create(owner)
            old_path = urlsplit(room["invite"]["url"]).path
            old_code = room["invite"]["code"]
            self.now += 60
            self.assertEqual(self.http("GET", old_path)[0], 410)
            self.assertEqual(self.join(guest, {"code": old_code}, status=410)["error"], "invite_expired")
            request = f"/v1/rooms/{room['id']}/invite"
            rotated = self.call("POST", request, owner["token"], {})["room"]["invite"]
            self.assertNotEqual(rotated["code"], old_code)
            self.assertEqual(self.join(guest, {"code": old_code}, status=410)["error"], "invite_revoked")
            self.call("DELETE", request, owner["token"])
            self.assertIsNone(self.create(owner)["invite"])
            self.assertEqual(self.http("GET", urlsplit(rotated["url"]).path)[0], 410)
            self.assertEqual(self.join(guest, {"code": rotated["code"]}, status=410)["error"], "invite_revoked")

    def test_expired_owner_hands_room_to_live_guest(self):
        owner, guest, room = self.pair()
        prefix = f"/v1/rooms/{room['id']}"
        self.now += LEASE_SECONDS - 1
        self.call("POST", f"{prefix}/heartbeat", guest["token"])
        self.now += 1
        restored = self.call("GET", "/v1/rooms/current", guest["token"])["room"]
        self.assertEqual(restored["ownerId"], guest["player"]["id"])
        self.assertIsNone(restored["invite"])
        self.assertGreater(restored["generation"], room["generation"])
        self.assertIsNone(self.call("GET", "/v1/rooms/current", owner["token"])["room"])
        self.assertEqual(self.call("POST", f"{prefix}/heartbeat", owner["token"], status=403)["error"],
                         "membership_inactive")

    def test_voice_grant_is_room_scoped_and_leaving_game_room_revokes_identity(self):
        secret = b"a-test-voice-secret-of-at-least-32-bytes"
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", secret)
        owner, guest, room = self.pair()
        prefix = f"/v1/rooms/{room['id']}"
        self.assertTrue(room["voiceAvailable"])
        self.assertEqual(self.call("POST", f"{prefix}/voice/token", self.player()["token"], {}, 403)["error"],
                         "membership_inactive")
        credential = self.call("POST", f"{prefix}/voice/token", guest["token"], {})
        self.assertEqual(credential["url"], "wss://voice.example")
        header, payload, signature = credential["token"].split(".")
        expected = base64.urlsafe_b64encode(hmac.digest(secret, f"{header}.{payload}".encode(), "sha256")).rstrip(b"=")
        self.assertEqual(signature.encode(), expected)
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        self.assertEqual(claims["video"]["room"], "boxforever-" + room["id"])
        self.assertEqual(claims["name"], guest["player"]["name"])
        self.assertTrue(claims["video"]["canSubscribe"])
        self.assertEqual(claims["video"]["canPublishSources"], ["microphone"])
        self.assertFalse(claims["video"]["canPublishData"])
        self.assertNotIn("roomAdmin", claims["video"])
        self.assertEqual(claims["exp"], self.now + VOICE_TOKEN_SECONDS)
        self.assertEqual(credential, self.call("POST", f"{prefix}/voice/token", guest["token"], {}))
        self.call("POST", f"{prefix}/leave", guest["token"], status=204)
        self.assertEqual(self.rooms.voice_removals(), [(room["id"], claims["sub"], self.now)])
        self.rooms.complete_voice_removal(claims["sub"], self.now)
        self.join(guest, {"code": self.create(owner)["invite"]["code"]})
        restored = self.call("POST", f"{prefix}/voice/token", guest["token"], {})
        self.assertNotEqual(restored["token"], credential["token"])
        self.now += VOICE_TOKEN_SECONDS
        self.assertEqual(self.rooms.voice_removals(), [(room["id"], claims["sub"], self.now)])
        self.rooms.complete_voice_removal(claims["sub"], self.now)
        self.assertEqual(self.rooms.voice_removals(), [])
        self.assertIsNotNone(self.call("GET", "/v1/rooms/current", owner["token"])["room"])

    def test_voice_opt_out_preserves_membership_and_bounds_grant_by_lease(self):
        owner, guest, room = self.pair()
        prefix = f"/v1/rooms/{room['id']}"
        self.assertFalse(room["voiceAvailable"])
        self.assertEqual(self.call("POST", f"{prefix}/voice/token", owner["token"], {}, 404)["error"], "voice_disabled")
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48)
        self.now += LEASE_SECONDS - 4
        initial = self.call("POST", f"{prefix}/voice/token", guest["token"], {})
        self.assertEqual(initial["expiresAt"], self.now + 4)
        self.call("POST", f"{prefix}/voice/leave", guest["token"], status=204)
        self.assertEqual(len(self.call("GET", "/v1/rooms/current", guest["token"])["room"]["members"]), 2)
        self.assertEqual(len(self.rooms.voice_removals()), 1)
        fresh = self.call("POST", f"{prefix}/voice/token", guest["token"], {})
        self.assertNotEqual(fresh["token"], initial["token"])
        self.now += 6
        self.assertEqual(len(self.rooms.voice_removals()), 2)
        self.assertIsNone(self.call("GET", "/v1/rooms/current", guest["token"])["room"])

    def test_voice_administration_uses_the_private_origin_only(self):
        for origin in ("http://voice.example", "http://127.0.0.1/path", "https://user@voice.example"):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48, admin_url=origin)
        self.rooms.voice = LiveKitVoice("wss://voice.example", "voice-test", b"x" * 48,
                                       admin_url="http://127.0.0.1:7880")
        _, guest, room = self.pair()
        credential = self.call("POST", f"/v1/rooms/{room['id']}/voice/token", guest["token"], {})
        self.assertEqual(credential["url"], "wss://voice.example")
        self.call("POST", f"/v1/rooms/{room['id']}/leave", guest["token"], status=204)
        [removal] = self.rooms.voice_removals()
        with patch("online.rooms.voice.build_opener") as open_factory:
            opener = open_factory.return_value.open
            opener.return_value.__enter__.return_value.status = 200
            self.assertTrue(self.rooms.voice.remove(*removal))
            request = opener.call_args.args[0]
            self.assertEqual(request.full_url, "http://127.0.0.1:7880/twirp/livekit.RoomService/RemoveParticipant")
            self.assertEqual(json.loads(request.data), {"room": "boxforever-" + room["id"], "identity": removal[1]})

    def test_transport_credentials_and_exact_sdp_exchange(self):
        owner, guest, room = self.pair()
        outsider = self.player()
        other_room = self.create(outsider)
        self.join(self.player(), {"code": other_room["invite"]["code"]})
        prefix = f"/v1/rooms/{room['id']}/transport"
        epoch = room["generation"]
        for player, role in ((owner, "offer"), (guest, "answer")):
            config = self.call("POST", f"{prefix}/prepare", player["token"], {**GAME, "generation": epoch})
            self.assertEqual((config["backend"], config["icePolicy"], config["role"]), ("libdatachannel", "auto", role))
            stun, credentials = config["iceServers"]
            self.assertEqual(stun, {"urls": ["stun:relay.example:3478"]})
            self.assertEqual(credentials["urls"], ["turn:relay.example:3478?transport=udp"])
            self.assertEqual(int(credentials["username"].split(":", 1)[0]), self.now + TURN_SECONDS)
            expected = base64.b64encode(hmac.digest(TURN_SECRET, credentials["username"].encode(), "sha1")).decode()
            self.assertEqual(credentials["credential"], expected)
        offer = {"generation": epoch, "sdp": OFFER}
        answer = {"generation": epoch, "sdp": ANSWER}
        read_peer = f"{prefix}/sdp?generation={epoch}"
        self.assertEqual(self.call("POST", f"{prefix}/sdp", guest["token"], answer, 409)["error"], "waiting_for_offer")
        self.call("POST", f"{prefix}/sdp", owner["token"], offer)
        self.call("POST", f"{prefix}/sdp", owner["token"], offer)
        self.assertEqual(self.call("POST", f"{prefix}/sdp", owner["token"], answer, 409)["error"],
                         "description_already_set")
        self.assertEqual(self.call("GET", read_peer, guest["token"])["sdp"], OFFER)
        self.assertIsNone(self.call("GET", read_peer, owner["token"])["sdp"])
        self.call("POST", f"{prefix}/sdp", guest["token"], answer)
        self.assertEqual(self.call("GET", read_peer, owner["token"])["sdp"], ANSWER)
        self.assertEqual(self.call("GET", read_peer, outsider["token"], status=403)["error"], "membership_inactive")
        next_epoch = self.call("POST", f"{prefix}/restart", guest["token"], {"generation": epoch})["generation"]
        self.assertGreater(next_epoch, epoch)
        self.assertEqual(self.call("GET", read_peer, guest["token"], status=409)["error"], "stale_generation")
        self.call("POST", f"{prefix}/prepare", owner["token"], {**GAME, "generation": next_epoch})
        self.assertIsNone(self.call("GET", f"{prefix}/sdp?generation={next_epoch}", owner["token"])["sdp"])
        self.call("POST", f"/v1/rooms/{room['id']}/leave", guest["token"], status=204)
        self.assertEqual(self.call("POST", f"{prefix}/prepare", guest["token"], {**GAME, "generation": next_epoch}, 403)["error"],
                         "membership_inactive")

    def test_fresh_launch_after_in_place_retry_replaces_old_description(self):
        owner, guest, room = self.pair()
        prefix = f"/v1/rooms/{room['id']}/transport"
        host_run, old_run, new_run = "a" * 32, "b" * 32, "c" * 32

        def prepare(player, run, generation, *, fresh=False, status=200):
            return self.call("POST", f"{prefix}/prepare", player["token"],
                             {**GAME, "generation": generation, "runId": run, "newLaunch": fresh}, status)

        original = room["generation"]
        prepare(owner, host_run, original, fresh=True)
        prepare(guest, old_run, original, fresh=True)
        retry = self.call("POST", f"{prefix}/restart", owner["token"], {"generation": original})["generation"]
        prepare(owner, host_run, retry)
        prepare(guest, old_run, retry)
        self.call("POST", f"{prefix}/sdp", owner["token"], {"generation": retry, "sdp": OFFER})
        self.call("POST", f"{prefix}/sdp", guest["token"], {"generation": retry, "sdp": ANSWER})

        fresh = prepare(guest, new_run, retry, fresh=True)["generation"]
        self.assertEqual(fresh, retry + 1)
        self.assertEqual(prepare(guest, old_run, fresh, status=409)["error"], "transport_replaced")
        self.assertEqual(prepare(guest, new_run, fresh, fresh=True)["generation"], fresh)
        self.assertIsNone(self.call("GET", f"{prefix}/sdp?generation={fresh}", guest["token"])["sdp"])
        self.assertEqual(self.call("POST", f"{prefix}/sdp", guest["token"],
                                   {"generation": retry, "sdp": ANSWER}, 409)["error"], "stale_generation")
        prepare(owner, host_run, fresh)
        self.call("POST", f"{prefix}/sdp", owner["token"], {"generation": fresh, "sdp": OFFER})
        self.call("POST", f"{prefix}/sdp", guest["token"], {"generation": fresh, "sdp": ANSWER})
        restored = self.call("GET", "/v1/rooms/current", guest["token"])["room"]
        self.assertEqual(restored["id"], room["id"])
        self.assertEqual(len(restored["members"]), 2)

    def test_restart_preserves_invitation_and_membership_but_discards_signaling(self):
        owner, guest, room = self.pair()
        invite = self.create(owner)["invite"]
        prefix = f"/v1/rooms/{room['id']}/transport"
        self.call("POST", f"{prefix}/prepare", owner["token"], {**GAME, "generation": room["generation"]})
        self.call("POST", f"{prefix}/sdp", owner["token"], {"generation": room["generation"], "sdp": OFFER})
        self.shutdown()
        self.boot()
        restored = self.call("GET", "/v1/rooms/current", guest["token"])["room"]
        self.assertEqual(restored["id"], room["id"])
        self.assertEqual(len(restored["members"]), 2)
        self.assertEqual(self.create(owner)["invite"], invite)
        self.assertGreater(restored["generation"], room["generation"])
        self.assertEqual(self.call("GET", f"{prefix}/sdp?generation={room['generation']}", guest["token"], status=409)["error"],
                         "stale_generation")
        self.call("POST", f"{prefix}/prepare", guest["token"], {**GAME, "generation": restored["generation"]})
        self.assertIsNone(self.call("GET", f"{prefix}/sdp?generation={restored['generation']}", guest["token"])["sdp"])
        with closing(sqlite3.connect(self.database)) as stored:
            saved = " ".join(stored.iterdump())
        self.assertNotIn(owner["token"], saved)
        self.assertNotIn(invite["code"], saved)
        self.assertNotIn(invite["url"].rsplit("/", 1)[-1], saved)
        self.assertNotIn("UDP/DTLS/SCTP", saved)

    def test_http_size_and_code_attempt_limits(self):
        status, payload, _ = self.http("POST", "/v1/players", data=b"x" * 65537,
                                       headers={"Content-Type": "application/json"})
        self.assertEqual((status, payload["error"]), (413, "body_too_large"))
        player = self.player()
        with patch("online.rooms.server.time.monotonic", return_value=60):
            for _ in range(12):
                self.call("POST", "/v1/invites/preview", player["token"], {"code": "0000-0000"}, status=404)
            status, payload, headers = self.http("POST", "/v1/invites/preview", player["token"], {"code": "0000-0000"},
                                                 {"X-Real-IP": "198.51.100.1"})
        self.assertEqual((status, payload["error"]), (429, "rate_limited"))
        self.assertEqual(headers["Retry-After"], "60")

    def test_proxy_rate_limits_use_only_the_configured_source(self):
        self.service.trust_local_proxy = True
        path = "/v1/players"
        self.call("POST", path, status=400)
        with patch("online.rooms.server.time.monotonic", return_value=60):
            address = {"X-Real-IP": "198.51.100.1"}
            for _ in range(20):
                self.assertEqual(self.http("POST", path, headers=address)[0], 201)
            self.assertEqual(self.http("POST", path, headers=address)[0], 429)
            self.assertEqual(self.http("POST", path, headers={"X-Real-IP": "198.51.100.2"})[0], 201)


if __name__ == "__main__":
    unittest.main()
