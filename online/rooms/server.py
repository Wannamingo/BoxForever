"""Loopback HTTP entry point for the BoxForever room service."""

import argparse
from collections import Counter
import html
from http import HTTPStatus
from ipaddress import ip_address
import json
from pathlib import Path
import re
from socketserver import ThreadingMixIn
import threading
import time
from urllib.parse import parse_qs, urlsplit
from wsgiref.simple_server import WSGIRequestHandler, WSGIServer, make_server

from .friends import Friends
from .model import Rejected, Rooms, TOKEN, shape
from .voice import LiveKitVoice, enforce_voice_revocations


MAX_BODY = 65536
ROOM_PATH = re.compile(r"/v1/rooms/([a-f0-9]{32})/"
                       r"(heartbeat|leave|invite|join|unlist|ready|settings|kick|block|"
                       r"transport/(?:prepare|restart|sdp)|voice/(?:token|leave))")
BLOCK_PATH = re.compile(r"/v1/players/blocks/([a-f0-9]{32})")
PEER_SDP_PATH = re.compile(r"/v1/rooms/([a-f0-9]{32})/transport/peers/([a-f0-9]{32})/sdp")
ASSET_LINKS_PATH = "/.well-known/assetlinks.json"
ANDROID_PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
CERT_SHA256 = re.compile(r"(?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{64}")
HEADERS = [
    ("Cache-Control", "no-store"),
    ("Referrer-Policy", "no-referrer"),
    ("X-Content-Type-Options", "nosniff"),
    ("X-Robots-Tag", "noindex, nofollow"),
    ("Content-Security-Policy", "default-src 'none'; base-uri 'none'; frame-ancestors 'none'"),
]
INVITE_COPY = {
    "en": ("{name} invited you to play {game}", "Invitation code", "Get BoxForever",
           "If you already have BoxForever, open this link in the app or enter the code there.",
           "This invitation is unavailable."),
    "ru": ("{name} приглашает сыграть в {game}", "Код приглашения", "Скачать BoxForever",
           "Если BoxForever уже установлен, откройте ссылку в приложении или введите там код.",
           "Это приглашение недоступно."),
    "es": ("{name} te invita a jugar a {game}", "Código de invitación", "Descargar BoxForever",
           "Si ya tienes BoxForever, abre el enlace en la aplicación o introduce el código allí.",
           "Esta invitación no está disponible."),
    "pt": ("{name} convidou você para jogar {game}", "Código do convite", "Baixar BoxForever",
           "Se você já tem o BoxForever, abra o link no aplicativo ou digite o código nele.",
           "Este convite está indisponível."),
}


class RateLimits:
    def __init__(self):
        self.lock = threading.Lock()
        self.window = None
        self.counts = Counter()

    def take(self, category, key, limit):
        window = int(time.monotonic()) // 60
        with self.lock:
            if window != self.window:
                self.window = window
                self.counts.clear()
            bucket = category, key
            if self.counts[bucket] >= limit or (bucket not in self.counts and len(self.counts) >= 4096):
                raise Rejected(429, "rate_limited")
            self.counts[bucket] += 1


def unique_fields(pairs):
    item = {}
    for key, value in pairs:
        if key in item:
            raise ValueError("Duplicate JSON key")
        item[key] = value
    return item


def body(environ):
    content_type = environ.get("CONTENT_TYPE", "").split(";", 1)[0].strip().lower()
    if environ.get("HTTP_TRANSFER_ENCODING"):
        raise Rejected(415, "expected_json")
    length = environ.get("CONTENT_LENGTH", "")
    if length and (not length.isascii() or not length.isdecimal() or len(length) > 8):
        raise Rejected(400, "invalid_content_length")
    size = int(length or 0)
    if size > MAX_BODY:
        raise Rejected(413, "body_too_large")
    if not size:
        return {}
    if content_type != "application/json":
        raise Rejected(415, "expected_json")
    raw = environ["wsgi.input"].read(size)
    try:
        if len(raw) != size:
            raise ValueError("Incomplete body")
        parsed = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    except (ValueError, RecursionError):
        raise Rejected(400, "invalid_json") from None
    if not isinstance(parsed, dict):
        raise Rejected(400, "invalid_request")
    return parsed


def auth(environ):
    scheme, _, token = environ.get("HTTP_AUTHORIZATION", "").partition(" ")
    return token if scheme.lower() == "bearer" else ""


def query_generation(environ):
    try:
        args = parse_qs(environ.get("QUERY_STRING", ""), strict_parsing=True, max_num_fields=1)
    except ValueError:
        raise Rejected(400, "invalid_generation") from None
    values = args.get("generation", [])
    if len(values) != 1 or not re.fullmatch(r"[0-9]{1,16}", values[0]):
        raise Rejected(400, "invalid_generation")
    return int(values[0])


def association(origin, package, fingerprints):
    if not package and not fingerprints:
        return None
    address = urlsplit(origin)
    if (address.scheme != "https" or address.port not in (None, 443) or
            not package or not ANDROID_PACKAGE.fullmatch(package) or not fingerprints or
            len(fingerprints) > 8 or any(not CERT_SHA256.fullmatch(item) for item in fingerprints)):
        raise ValueError("App Links require an HTTPS origin on port 443, an Android package, and SHA-256 fingerprints")
    values = {item.replace(":", "").upper() for item in fingerprints}
    return [{
        "relation": ["delegate_permission/common.handle_all_urls"],
        "target": {
            "namespace": "android_app",
            "package_name": package,
            "sha256_cert_fingerprints": [":".join(value[i:i + 2] for i in range(0, 64, 2)) for value in sorted(values)],
        },
    }]


class Service:
    def __init__(self, rooms, install_url, *, trust_local_proxy=False, asset_links=None):
        self.rooms = rooms
        self.friends = Friends(rooms)
        self.install_url = install_url
        self.trust_local_proxy = trust_local_proxy
        self.asset_links = asset_links
        self.limits = RateLimits()

    def source(self, environ):
        source = environ.get("REMOTE_ADDR", "")
        if self.trust_local_proxy and source == "127.0.0.1":
            forwarded = environ.get("HTTP_X_REAL_IP", "")
            try:
                return str(ip_address(forwarded))
            except ValueError:
                raise Rejected(400, "invalid_proxy_source") from None
        return source

    def invitation_page(self, environ, token):
        preferred = environ.get("HTTP_ACCEPT_LANGUAGE", "en").split(",", 1)[0].split(";", 1)[0].strip()
        language = preferred.split("-", 1)[0].lower()
        title, code, install, note, unavailable = INVITE_COPY.get(language, INVITE_COPY["en"])
        language = language if language in INVITE_COPY else "en"
        self.limits.take("html", self.source(environ), 120)
        try:
            if not TOKEN.fullmatch(token):
                raise Rejected(404, "invite_not_found")
            invite = self.rooms.preview({"token": token})
        except Rejected as error:
            return error.status, "text/html; charset=utf-8", self.page(language, unavailable, "")
        title = title.format(name=invite["ownerName"], game=invite["profile"]["title"])
        details = (f"<p>{code}: <strong>{html.escape(invite['code'])}</strong></p><p>{note}</p>"
                   f'<p><a href="{html.escape(self.install_url, quote=True)}" rel="noreferrer">{install}</a></p>')
        if self.rooms.origin.startswith("http://127.0.0.1:"):
            details += f'<p><a href="boxforever-online-qa://invite/{token}">Open BoxForever QA</a></p>'
        return 200, "text/html; charset=utf-8", self.page(language, title, details)

    @staticmethod
    def page(language, title, details):
        safe = html.escape(title)
        return (f'<!doctype html><html lang="{language}"><meta charset="utf-8">'
                f'<meta name="viewport" content="width=device-width, initial-scale=1">'
                f'<title>{safe}</title><main><h1>{safe}</h1>{details}</main></html>').encode()

    def dispatch(self, environ):
        path = environ.get("PATH_INFO", "")
        method = environ["REQUEST_METHOD"]
        token = auth(environ)
        if path == ASSET_LINKS_PATH and self.asset_links is not None:
            if method in {"GET", "HEAD"}:
                return self.json(200, self.asset_links)
            raise Rejected(405, "method_not_allowed")
        if method in {"GET", "HEAD"} and path.startswith("/online/invite/"):
            return self.invitation_page(environ, path.removeprefix("/online/invite/"))
        if method == "GET" and path == "/v1/profiles":
            disc_beta = environ.get("QUERY_STRING") == "betaDisc=1"
            data = {"profiles": self.rooms.profiles(disc_beta=disc_beta), "moderation": True, "roomSettings": True, "roomDetails": True,
                    "maxRoomCapacity": self.rooms.max_capacity, "capacityOnCreate": True, "roomExtras": True, "friends": True}
            if self.rooms.public_catalog:
                data["catalog"] = {"voiceAvailable": self.rooms.voice is not None}
            return self.json(200, data)
        if method == "GET" and path == "/v1/rooms/current":
            return self.json(200, self.rooms.current(token))
        if method == "POST" and path.startswith("/v1/friends/"):
            return self.friends_request(environ, token, path.removeprefix("/v1/friends/"))
        if method == "POST" and path == "/v1/players":
            self.limits.take("register", self.source(environ), 20)
            return self.json(201, self.rooms.register(body(environ)))
        if path == "/v1/players/self" and method == "GET":
            self.limit_actor(environ, token, "profile", 120, 25)
            return self.json(200, self.rooms.player_profile(token))
        if path == "/v1/players/self" and method == "POST":
            self.limit_actor(environ, token, "profile_rename", 30, 8)
            return self.json(200, self.rooms.rename_player(token, body(environ)))
        if method == "GET" and path == "/v1/players/blocks":
            self.limit_actor(environ, token, "block_list", 90, 24)
            return self.json(200, self.rooms.blocked_players(token))
        if method == "DELETE" and (match := BLOCK_PATH.fullmatch(path)):
            self.limit_actor(environ, token, "moderation", 60, 16)
            shape(body(environ), ())
            self.rooms.unblock(token, match[1])
            return 204, "application/json", b""
        if method == "POST" and path == "/v1/rooms":
            self.limit_actor(environ, token, "private_create", 30, 8)
            return self.json(200, self.rooms.create(token, body(environ)))
        if method == "POST" and path == "/v1/rooms/catalog":
            self.limit_public(environ, token, "catalog", 120, 24)
            return self.json(200, self.rooms.catalog(token, body(environ)))
        if method == "POST" and path == "/v1/rooms/public":
            self.limit_public(environ, token, "public_create", 30, 8)
            return self.json(200, self.rooms.create_public(token, body(environ)))
        if method == "POST" and path in {"/v1/invites/preview", "/v1/invites/join"}:
            self.limit_actor(environ, token, "invite", 60, 12)
            request = body(environ)
            result = self.rooms.join(token, request) if path.endswith("/join") else self.rooms.preview(request, token=token)
            return self.json(200, result)
        if match := PEER_SDP_PATH.fullmatch(path):
            room_id, peer = match.groups()
            if method == "GET":
                return self.json(200, self.rooms.peer_sdp(token, room_id, peer, query_generation(environ)))
            if method == "POST":
                request = body(environ)
                shape(request, ("generation", "sdp"))
                if not isinstance(request["sdp"], str):
                    raise Rejected(400, "invalid_sdp")
                return self.json(200, self.rooms.peer_sdp(token, room_id, peer, request["generation"], request["sdp"]))
            raise Rejected(405, "method_not_allowed")
        match = ROOM_PATH.fullmatch(path)
        if match:
            return self.room_request(environ, token, *match.groups())
        raise Rejected(404, "not_found")

    def friends_request(self, environ, token, action):
        if action in {"renew", "restore"}:
            self.limits.take("friends_" + action, self.source(environ), 12)
            handler = self.friends.renew if action == "renew" else self.friends.restore
            return self.json(200, handler(body(environ)))
        handlers = {
            "enroll": self.friends.enroll,
            "state": self.friends.state,
            "recovery-key": self.friends.recovery_key,
            "request": self.friends.request,
            "accept": lambda actor, request: self.friends.relationship(actor, request, accept=True),
            "remove": lambda actor, request: self.friends.relationship(actor, request, accept=False),
            "invite": self.friends.send_invite,
            "join": lambda actor, request: self.friends.answer_invite(actor, request, join=True),
            "dismiss": lambda actor, request: self.friends.answer_invite(actor, request, join=False),
        }
        handler = handlers.get(action)
        if handler is None:
            raise Rejected(404, "not_found")
        polling = action == "state"
        self.limit_actor(environ, token, "friends_" + action, 120 if polling else 40, 15 if polling else 8)
        return self.json(200, handler(token, body(environ)))

    def limit_public(self, environ, token, action, ip_limit, player_limit):
        self.rooms.require_catalog()
        self.limit_actor(environ, token, action, ip_limit, player_limit)

    def limit_actor(self, environ, token, action, ip_limit, player_limit):
        player = self.rooms.authenticate(token)
        self.limits.take(action + "_ip", self.source(environ), ip_limit)
        self.limits.take(action + "_player", player, player_limit)

    def room_request(self, environ, token, room_id, action):
        method = environ["REQUEST_METHOD"]
        if action == "invite" and method in {"POST", "DELETE"}:
            self.limit_actor(environ, token, "invite_manage", 40, 10)
            shape(body(environ), ())
            return self.json(200, self.rooms.invite(token, room_id, replace=method == "POST"))
        if action == "transport/sdp" and method == "GET":
            return self.json(200, self.rooms.sdp(token, room_id, query_generation(environ)))
        if method != "POST":
            raise Rejected(405, "method_not_allowed")
        if action == "join":
            self.limit_public(environ, token, "public_join", 60, 12)
            return self.json(200, self.rooms.join_public(token, room_id, body(environ)))
        if action in {"kick", "block"}:
            self.limit_actor(environ, token, "moderation", 60, 16)
            update = self.rooms.kick if action == "kick" else self.rooms.block
            return self.json(200, update(token, room_id, body(environ)))
        if action in {"ready", "settings"}:
            self.limit_actor(environ, token, "room_" + action, 60, 16)
            update = self.rooms.set_ready if action == "ready" else self.rooms.edit_room
            return self.json(200, update(token, room_id, body(environ)))
        request = body(environ)
        if action == "unlist":
            shape(request, ())
            return self.json(200, self.rooms.unlist(token, room_id))
        if action == "heartbeat":
            shape(request, ())
            return self.json(200, self.rooms.heartbeat(token, room_id))
        if action == "leave":
            shape(request, ())
            self.rooms.leave(token, room_id)
            return 204, "application/json", b""
        if action in {"voice/token", "voice/leave"}:
            shape(request, ())
            if action == "voice/leave":
                self.rooms.leave_voice(token, room_id)
                return 204, "application/json", b""
            self.limits.take("voice_token", self.rooms.authenticate(token), 12)
            return self.json(200, self.rooms.voice_token(token, room_id))
        if action == "transport/prepare":
            return self.json(200, self.rooms.prepare(token, room_id, request))
        if action == "transport/restart":
            return self.json(200, self.rooms.restart(token, room_id, request))
        shape(request, ("generation", "sdp"))
        if not isinstance(request["sdp"], str):
            raise Rejected(400, "invalid_sdp")
        return self.json(200, self.rooms.sdp(token, room_id, request["generation"], request["sdp"]))

    @staticmethod
    def json(status, data):
        return status, "application/json; charset=utf-8", json.dumps(data, ensure_ascii=False).encode()

    def __call__(self, environ, start_response):
        try:
            status, content_type, payload = self.dispatch(environ)
        except Rejected as error:
            status, content_type, payload = self.json(error.status, {"error": error.code})
        headers = [*HEADERS, ("Content-Type", content_type), ("Content-Length", str(len(payload)))]
        if status == 429:
            headers.append(("Retry-After", "60"))
        start_response(f"{status} {HTTPStatus(status).phrase}", headers)
        return [b"" if environ["REQUEST_METHOD"] == "HEAD" else payload]


class QuietHandler(WSGIRequestHandler):
    def setup(self):
        self.request.settimeout(10)
        super().setup()

    def log_message(self, _format, *_args):
        # Access paths can hold an invite token. Don't log request lines, headers or bodies.
        pass


class LocalHTTPServer(ThreadingMixIn, WSGIServer):
    pass


def web_url(value, *, origin=False):
    try:
        parts = urlsplit(value)
        port = parts.port
        secure = parts.scheme == "https" or (parts.scheme == "http" and parts.hostname in {"127.0.0.1", "localhost"})
        if (not secure or not parts.hostname or parts.username is not None or parts.password is not None or
                parts.fragment or any(char.isspace() or ord(char) < 32 or char == "\\" for char in value) or
                port == 0 or
                (origin and (parts.path not in {"/", ""} or bool(parts.query)))):
            raise ValueError
    except ValueError:
        raise argparse.ArgumentTypeError("Expected an HTTPS URL or a local HTTP development URL") from None
    return value.rstrip("/") if origin else value


def turn_uri(uri):
    match = re.fullmatch(r"turn:[A-Za-z0-9.-]+:([0-9]{1,5})\?transport=udp", uri)
    if not match:
        raise argparse.ArgumentTypeError("Expected turn:hostname:port?transport=udp without credentials")
    if not 1 <= int(match[1]) <= 65535:
        raise argparse.ArgumentTypeError("Invalid TURN port")
    return uri


def secret_file(path):
    try:
        secret = path.read_bytes().strip()
    except OSError:
        raise argparse.ArgumentTypeError("Cannot read the configured secret file") from None
    if not re.fullmatch(rb"[!-~]{32,512}", secret):
        raise argparse.ArgumentTypeError("Use a printable secret of at least 32 characters")
    return secret


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--db", type=Path, required=True)
    parser.add_argument("--origin", required=True, type=lambda value: web_url(value, origin=True))
    parser.add_argument("--install-url", required=True, type=web_url)
    parser.add_argument("--invite-key-file", type=Path, required=True)
    parser.add_argument("--turn-secret-file", type=Path, required=True)
    parser.add_argument("--turn-url", type=turn_uri, required=True)
    parser.add_argument("--trust-local-proxy", action="store_true",
                        help="Use X-Real-IP overwritten by an exclusive local HTTPS reverse proxy")
    parser.add_argument("--livekit-url", help="WSS origin for optional room voice")
    parser.add_argument("--livekit-admin-url", help="Optional private HTTP(S) origin for LiveKit administration")
    parser.add_argument("--livekit-key", help="Server-side LiveKit API key")
    parser.add_argument("--livekit-secret-file", type=Path, help="Server-side LiveKit API secret file")
    parser.add_argument("--public-catalog", action="store_true", help="Enable M2 public room discovery and admission")
    parser.add_argument("--game-profiles", type=Path, help="Local JSON array of additional verified room profiles")
    parser.add_argument("--max-room-capacity", type=int, choices=(2, 3, 4), default=2,
                        help="Maximum explicit room capacity; use above two only on an isolated QA server")
    parser.add_argument("--android-package", help="Package name from the signed APK or installed app")
    parser.add_argument("--android-cert-sha256", action="append", default=[],
                        help="SHA-256 of the APK signing certificate; repeat to specify multiple signing certificates")
    args = parser.parse_args()
    try:
        invite_key = secret_file(args.invite_key_file)
        turn_secret = secret_file(args.turn_secret_file)
        asset_links = association(args.origin, args.android_package, args.android_cert_sha256)
        voice_args = (args.livekit_url, args.livekit_key, args.livekit_secret_file)
        if (any(voice_args) or args.livekit_admin_url is not None) and not all(voice_args):
            raise ValueError("Provide the URL, API key and API secret file together for LiveKit voice")
        voice = (LiveKitVoice(args.livekit_url, args.livekit_key, secret_file(args.livekit_secret_file),
                              admin_url=args.livekit_admin_url) if all(voice_args) else None)
    except (argparse.ArgumentTypeError, ValueError) as error:
        parser.error(str(error))
    if invite_key == turn_secret:
        parser.error("The invite and TURN secrets must differ")
    try:
        profiles = json.loads(args.game_profiles.read_text(encoding="utf-8")) if args.game_profiles else []
        if not isinstance(profiles, list):
            raise ValueError("Expected an array of game profiles")
        rooms = Rooms(args.db, invite_key=invite_key, origin=args.origin, turn_url=args.turn_url, turn_secret=turn_secret,
                      voice=voice, public_catalog=args.public_catalog, max_capacity=args.max_room_capacity,
                      additional_profiles=profiles)
    except (OSError, KeyError, TypeError, ValueError):
        parser.error("Cannot load room database or game profiles")
    try:
        service = Service(rooms, args.install_url, trust_local_proxy=args.trust_local_proxy, asset_links=asset_links)
        with (enforce_voice_revocations(rooms, voice),
              make_server("127.0.0.1", args.port, service,
                          server_class=LocalHTTPServer, handler_class=QuietHandler) as server):
            print(f"BoxForever rooms available on 127.0.0.1:{server.server_port}", flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        rooms.close()


if __name__ == "__main__":
    main()
