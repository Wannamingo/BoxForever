"""Short-lived LiveKit room grants and removal of departed participants."""
import base64
from contextlib import contextmanager
from dataclasses import dataclass
import hmac
import json
import re
import threading
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


VOICE_TOKEN_SECONDS = 60
REAPER_INTERVAL = 5


def b64(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def is_origin(url, secure, local):
    parsed = urlsplit(url)
    scheme_ok = parsed.scheme == secure or (parsed.scheme == local and parsed.hostname in {"localhost", "127.0.0.1"})
    return (scheme_ok and parsed.hostname and parsed.username is None and parsed.password is None
            and parsed.port != 0 and parsed.path in ("", "/") and not parsed.query and not parsed.fragment
            and not any(c.isspace() or ord(c) < 32 or c == "\\" for c in url))


@dataclass(frozen=True)
class LiveKitVoice:
    url: str
    api_key: str
    secret: bytes
    admin_url: str | None = None

    def __post_init__(self):
        if not is_origin(self.url, "wss", "ws"):
            raise ValueError("Use a LiveKit WSS origin or a loopback WS origin for local testing")
        if self.admin_url is not None and not is_origin(self.admin_url, "https", "http"):
            raise ValueError("Use an HTTPS or loopback HTTP origin for LiveKit administration")
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", self.api_key) or not re.fullmatch(rb"[!-~]{32,512}", self.secret):
            raise ValueError("Invalid LiveKit API key or secret")

    @staticmethod
    def room_name(room_id):
        return "boxforever-" + room_id

    def _jwt(self, subject, now, expires, grant, name=None):
        header = b64(b'{"alg":"HS256","typ":"JWT"}')
        claims = {"iss": self.api_key, "sub": subject, "nbf": now - 2, "exp": expires, "video": grant}
        if name is not None:
            claims["name"] = name
        body = b64(json.dumps(claims, separators=(",", ":")).encode())
        payload = header + b"." + body
        return (payload + b"." + b64(hmac.digest(self.secret, payload, "sha256"))).decode("ascii")

    def token(self, room_id, identity, now, expires, name=None):
        grant = {"roomJoin": True, "room": self.room_name(room_id),
                 "canSubscribe": True, "canPublish": True, "canPublishData": False,
                 "canPublishSources": ["microphone"], "canUpdateOwnMetadata": False}
        return self._jwt(identity, now, expires, grant, name)

    def remove(self, room_id, identity, now):
        room = self.room_name(room_id)
        token = self._jwt("boxforever-room-service", now, now + 20, {"room": room, "roomAdmin": True})
        signal = urlsplit(self.url)
        origin = self.admin_url or (("https" if signal.scheme == "wss" else "http") + "://" + signal.netloc)
        request = Request(origin.rstrip("/") + "/twirp/livekit.RoomService/RemoveParticipant",
                          data=json.dumps({"room": room, "identity": identity}).encode(),
                          headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        try:
            with build_opener(NoRedirect()).open(request, timeout=3) as response:
                return response.status == 200
        except HTTPError as error:
            if error.code == 404:
                try:
                    return json.loads(error.read(4096)).get("code") == "not_found"
                except (ValueError, AttributeError):
                    pass
        except (URLError, TimeoutError, OSError):
            pass
        return False


@contextmanager
def enforce_voice_revocations(rooms, voice):
    if voice is None:
        yield
        return
    stop = threading.Event()

    def reap():
        while not stop.is_set():
            for room_id, identity, now in rooms.voice_removals():
                if stop.is_set():
                    return
                if voice.remove(room_id, identity, now):
                    rooms.complete_voice_removal(identity, now)
            stop.wait(REAPER_INTERVAL)

    worker = threading.Thread(target=reap, name="boxforever-voice-reaper")
    worker.start()
    try:
        yield
    finally:
        stop.set()
        worker.join()
