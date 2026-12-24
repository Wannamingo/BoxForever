"""Authoritative room state and transport handoff for the first BoxForever beta."""

import base64
from contextlib import contextmanager
import hashlib
import hmac
import json
import re
import secrets
import sqlite3
import threading
import time
import unicodedata
import uuid

from .voice import REAPER_INTERVAL, VOICE_TOKEN_SECONDS


PROFILE = {
    "id": "halo2-usa-europe-base",
    "revision": 1,
    "title": "Halo 2",
    "titleId": "4D530064",
    "edition": "USA / Europe",
    "capacity": 2,
}
BUILD = {
    "titleId": PROFILE["titleId"],
    "xbeRevision": 3,
    "xbeSha256": "03215919bb7163259257d361f4c7bf802a7ab12aa85e2689436369b5c427935d",
    "titleUpdate": None,
    "mods": [],
}
ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
TOKEN = re.compile(r"[A-Za-z0-9_-]{43}")
CODE = re.compile(rf"[{ALPHABET}]{{4}}-?[{ALPHABET}]{{4}}")
RUN_ID = re.compile(r"[a-f0-9]{32}")
LEASE_SECONDS = 600
INVITE_SECONDS = 86400
SESSION_SECONDS = 30 * 86400
TURN_SECONDS = 300
HISTORY_SECONDS = 7 * 86400
MAX_SDP_BYTES = 32768
CATALOG_LIMIT = 30
MODERATION_LIMIT = 128
ROOM_LANGUAGES = ("any", "en", "ru", "es", "pt")
ROOM_REGIONS = ("africa", "asia", "europe", "north_america", "oceania", "south_america")
DISCORD_INVITE = re.compile(r"https://(?:discord\.gg/|discord\.com/invite/)[a-zA-Z0-9_-]{1,64}")
ROOM_PASSWORD_ROUNDS = 600_000
BUILD_FIELDS = ("profileId", "profileRevision", "build")


SCHEMA = """
CREATE TABLE IF NOT EXISTS players (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    token_digest BLOB NOT NULL UNIQUE,
    expires_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS players_expiry ON players(expires_at);
CREATE TABLE IF NOT EXISTS friend_profiles (
    player_id TEXT PRIMARY KEY REFERENCES players(id) ON DELETE CASCADE,
    code TEXT NOT NULL UNIQUE,
    device_digest BLOB NOT NULL UNIQUE,
    seen_at INTEGER NOT NULL DEFAULT 0,
    show_presence INTEGER NOT NULL DEFAULT 1 CHECK(show_presence IN (0, 1))
);
CREATE TABLE IF NOT EXISTS friend_recovery (
    player_id TEXT PRIMARY KEY REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    digest BLOB NOT NULL UNIQUE
);
CREATE TABLE IF NOT EXISTS friendships (
    low_id TEXT NOT NULL REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    high_id TEXT NOT NULL REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    requester_id TEXT NOT NULL REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    requested_at INTEGER NOT NULL,
    accepted INTEGER NOT NULL DEFAULT 0 CHECK(accepted IN (0, 1)),
    PRIMARY KEY (low_id, high_id),
    CHECK(low_id < high_id AND requester_id IN (low_id, high_id))
);
CREATE INDEX IF NOT EXISTS friendships_high ON friendships(high_id);
CREATE TABLE IF NOT EXISTS rooms (
    id TEXT PRIMARY KEY,
    owner_id TEXT NOT NULL REFERENCES players(id),
    profile_id TEXT NOT NULL,
    profile_revision INTEGER NOT NULL,
    generation INTEGER NOT NULL DEFAULT 0,
    closed_at INTEGER
);
CREATE TABLE IF NOT EXISTS public_rooms (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    language TEXT NOT NULL,
    voice_expected INTEGER NOT NULL CHECK(voice_expected IN (0, 1))
);
CREATE INDEX IF NOT EXISTS public_rooms_language ON public_rooms(language);
CREATE TABLE IF NOT EXISTS members (
    player_id TEXT PRIMARY KEY REFERENCES players(id),
    room_id TEXT NOT NULL REFERENCES rooms(id),
    joined_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS friend_room_invites (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    sender_id TEXT NOT NULL REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    recipient_id TEXT NOT NULL REFERENCES friend_profiles(player_id) ON DELETE CASCADE,
    expires_at INTEGER NOT NULL,
    UNIQUE (room_id, sender_id, recipient_id)
);
CREATE INDEX IF NOT EXISTS friend_room_invites_recipient ON friend_room_invites(recipient_id);
CREATE INDEX IF NOT EXISTS members_room ON members(room_id);
CREATE INDEX IF NOT EXISTS members_expiry ON members(expires_at);
CREATE TABLE IF NOT EXISTS ready_members (
    player_id TEXT PRIMARY KEY REFERENCES members(player_id) ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS room_names (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    name TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS room_descriptions (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    description TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS room_extras (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    region TEXT,
    discord TEXT
);
CREATE TABLE IF NOT EXISTS room_passwords (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    salt BLOB NOT NULL,
    digest BLOB NOT NULL
);
CREATE TABLE IF NOT EXISTS room_builds (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    build TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS room_limits (
    room_id TEXT PRIMARY KEY REFERENCES rooms(id) ON DELETE CASCADE,
    capacity INTEGER NOT NULL CHECK(capacity BETWEEN 2 AND 4)
);
CREATE TABLE IF NOT EXISTS room_exclusions (
    room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    player_id TEXT NOT NULL REFERENCES players(id) ON DELETE CASCADE,
    PRIMARY KEY (room_id, player_id)
);
CREATE TABLE IF NOT EXISTS player_blocks (
    blocker_id TEXT NOT NULL REFERENCES players(id) ON DELETE CASCADE,
    blocked_id TEXT NOT NULL REFERENCES players(id) ON DELETE CASCADE,
    PRIMARY KEY (blocker_id, blocked_id)
);
CREATE INDEX IF NOT EXISTS player_blocks_blocked ON player_blocks(blocked_id, blocker_id);
CREATE VIEW IF NOT EXISTS room_denials AS
    SELECT room_id, player_id FROM room_exclusions
    UNION ALL
    SELECT members.room_id, player_blocks.blocked_id FROM members
        JOIN player_blocks ON player_blocks.blocker_id=members.player_id
    UNION ALL
    SELECT members.room_id, player_blocks.blocker_id FROM members
        JOIN player_blocks ON player_blocks.blocked_id=members.player_id;
CREATE TABLE IF NOT EXISTS room_voice (
    identity TEXT PRIMARY KEY,
    room_id TEXT NOT NULL,
    player_id TEXT NOT NULL,
    token_expires_at INTEGER NOT NULL,
    revoked_at INTEGER,
    next_removal_at INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS room_voice_active_member ON room_voice(room_id, player_id) WHERE revoked_at IS NULL;
CREATE INDEX IF NOT EXISTS room_voice_removal ON room_voice(next_removal_at) WHERE revoked_at IS NOT NULL;
CREATE TABLE IF NOT EXISTS invites (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    token_digest BLOB NOT NULL UNIQUE,
    code_digest BLOB NOT NULL UNIQUE,
    expires_at INTEGER NOT NULL,
    revoked_at INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS invites_current ON invites(room_id) WHERE revoked_at IS NULL;
"""


class Rejected(Exception):
    def __init__(self, status, code):
        super().__init__(code)
        self.status = status
        self.code = code


def shape(body, required, optional=()):
    if not isinstance(body, dict) or set(required) - body.keys() or body.keys() - set(required) - set(optional):
        raise Rejected(400, "invalid_request")


def validate_build(body, expected, title_id=None):
    build = body.get("build")
    shape(build, BUILD)
    title_update = build["titleUpdate"]
    if (any(type(build[key]) is not type(BUILD[key]) for key in BUILD if key != "titleUpdate") or
            not re.fullmatch(r"[a-f0-9]{64}", build["xbeSha256"]) or not 0 <= build["xbeRevision"] <= 0xFFFFFFFF or
            (title_update is not None and (type(title_update) is not int or not 0 <= title_update <= 0xFFFFFFFF))):
        raise Rejected(400, "invalid_build")
    if (build["titleId"] != (expected["titleId"] if expected is not None else title_id) or
            expected is not None and any(build[key] != expected[key] for key in ("xbeRevision", "xbeSha256"))):
        raise Rejected(409, "incompatible_edition")
    if build["mods"]:
        raise Rejected(409, "incompatible_mods")
    if expected is not None and title_update != expected["titleUpdate"]:
        raise Rejected(409, "incompatible_title_update")


class Rooms:
    def __init__(self, path, *, invite_key, origin, turn_url, turn_secret, voice=None,
                 public_catalog=False, max_capacity=2, clock=time.time, additional_profiles=()):
        if type(max_capacity) is not int or not 2 <= max_capacity <= 4:
            raise ValueError("Invalid System Link room capacity")
        self.voice = voice
        self.public_catalog = public_catalog
        self.max_capacity = max_capacity
        self._profiles = {(PROFILE["id"], PROFILE["revision"]): (PROFILE, BUILD)}
        for entry in additional_profiles:
            profile, build = entry["profile"], entry["build"]
            key = profile["id"], profile["revision"]
            if (set(profile) != {"id", "revision", "title", "titleId", "edition", "capacity", "network"} or
                    key in self._profiles or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", key[0]) or
                    type(key[1]) is not int or key[1] < 1 or
                    profile.get("network") not in {"system_link", "xbox_live"} or
                    not isinstance(profile.get("title"), str) or not profile["title"].strip() or
                    not isinstance(profile.get("edition"), str) or not profile["edition"].strip() or
                    type(profile.get("capacity")) is not int or not 2 <= profile["capacity"] <= max_capacity or
                    not isinstance(profile.get("titleId"), str) or
                    not re.fullmatch(r"[A-F0-9]{8}", profile["titleId"])):
                raise ValueError(f"Invalid room profile {key!r}")
            if build is not None:
                try:
                    validate_build({"build": build}, None, profile["titleId"])
                except Rejected as error:
                    raise ValueError(f"Invalid game build for {key!r}") from error
            self._profiles[key] = (dict(profile), dict(build) if build is not None else None)
        self.invite_key = invite_key
        self.origin = origin
        self.turn_url = turn_url
        self.stun_url = "stun:" + turn_url.removeprefix("turn:").partition("?")[0]
        self.turn_secret = turn_secret
        self.clock = clock
        self.lock = threading.Lock()
        self.db = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        try:
            self.db.execute("PRAGMA foreign_keys=ON")
            self.db.execute("PRAGMA journal_mode=WAL")
            self.db.execute("PRAGMA temp_store=MEMORY")
            version = self.db.execute("PRAGMA user_version").fetchone()[0]
            if version not in (0, 1):
                raise ValueError("Unsupported room database schema")
            self.db.executescript("BEGIN IMMEDIATE;\n" + SCHEMA + "\nPRAGMA user_version=1; COMMIT;")
            self.db.execute("""CREATE TEMP TABLE transport (
                room_id TEXT NOT NULL,
                player_id TEXT NOT NULL,
                run_id TEXT,
                sdp TEXT,
                PRIMARY KEY(room_id, player_id)
            )""")
            self.db.execute("""CREATE TEMP TABLE peer_descriptions (
                room_id TEXT NOT NULL, sender TEXT NOT NULL, recipient TEXT NOT NULL, sdp TEXT NOT NULL,
                PRIMARY KEY(room_id, sender, recipient)
            )""")
            # A service restart cannot resurrect a native launch from an old signaling generation.
            self.db.execute("UPDATE rooms SET generation=generation+1 WHERE closed_at IS NULL")
        except BaseException:
            self.db.close()
            raise

    def close(self):
        self.db.close()

    @contextmanager
    def transaction(self):
        with self.lock:
            self.db.execute("BEGIN IMMEDIATE")
            try:
                yield self.db
                self.db.commit()
            except BaseException:
                self.db.rollback()
                raise

    def _player(self, db, token, now):
        if not isinstance(token, str) or not TOKEN.fullmatch(token):
            raise Rejected(401, "authentication_required")
        player = db.execute("SELECT id, name, expires_at FROM players WHERE token_digest=? AND expires_at>?",
                            (hashlib.sha256(token.encode()).digest(), now)).fetchone()
        if player is None:
            raise Rejected(401, "session_expired")
        return player

    def authenticate(self, token):
        with self.lock:
            return self._player(self.db, token, int(self.clock()))["id"]

    @contextmanager
    def session(self, token):
        with self.transaction() as db:
            now = int(self.clock())
            player = self._player(db, token, now)
            self._expire(db, now)
            yield db, player, now

    @staticmethod
    def _display_name(name):
        if not isinstance(name, str):
            raise Rejected(400, "invalid_name")
        name = unicodedata.normalize("NFC", name).strip()
        if not 1 <= len(name) <= 32 or any(unicodedata.category(char).startswith("C") for char in name):
            raise Rejected(400, "invalid_name")
        return name

    @staticmethod
    def _description(value):
        if value is None:
            return None
        if not isinstance(value, str):
            raise Rejected(400, "invalid_description")
        value = unicodedata.normalize("NFC", value.replace("\r\n", "\n")).strip()
        if len(value) > 240 or any(
            char != "\n" and unicodedata.category(char).startswith("C") for char in value
        ):
            raise Rejected(400, "invalid_description")
        return value or None

    def register(self, body):
        shape(body, (), ("name",))
        name = self._display_name(body.get("name", f"Player {secrets.randbelow(10000):04d}"))
        player_id = uuid.uuid4().hex
        token = secrets.token_urlsafe(32)
        expires = int(self.clock()) + SESSION_SECONDS
        with self.transaction() as db:
            db.execute("INSERT INTO players VALUES (?, ?, ?, ?)",
                       (player_id, name, hashlib.sha256(token.encode()).digest(), expires))
        return {"player": {"id": player_id, "name": name}, "token": token, "expiresAt": expires}

    def player_profile(self, token):
        with self.session(token) as (_, player, _):
            return {"player": {"id": player["id"], "name": player["name"]}}

    def rename_player(self, token, body):
        shape(body, ("name",))
        name = self._display_name(body["name"])
        with self.session(token) as (db, player, now):
            actor = player["id"]
            db.execute("UPDATE players SET name=? WHERE id=?", (name, actor))
            room_id = self._room_for(db, actor)
            return {"player": {"id": actor, "name": name},
                    "room": self._view(db, room_id, actor, now) if room_id else None}

    @staticmethod
    def _reset_transport(db, room_id):
        db.execute("UPDATE rooms SET generation=generation+1 WHERE id=?", (room_id,))
        db.execute("DELETE FROM transport WHERE room_id=?", (room_id,))
        db.execute("DELETE FROM peer_descriptions WHERE room_id=?", (room_id,))

    @staticmethod
    def _revoke_invite(db, room_id, now):
        db.execute("UPDATE invites SET revoked_at=? WHERE room_id=? AND revoked_at IS NULL", (now, room_id))

    def _membership_changed(self, db, room_id, now):
        self._reset_transport(db, room_id)
        db.execute("""UPDATE room_voice SET revoked_at=?
            WHERE room_id=? AND revoked_at IS NULL AND NOT EXISTS (
              SELECT 1 FROM members WHERE members.room_id=room_voice.room_id AND members.player_id=room_voice.player_id)""",
                   (now, room_id))
        room = db.execute("SELECT owner_id FROM rooms WHERE id=?", (room_id,)).fetchone()
        members = db.execute("SELECT player_id FROM members WHERE room_id=? ORDER BY joined_at, player_id",
                             (room_id,)).fetchall()
        if not members:
            self._revoke_invite(db, room_id, now)
            db.execute("DELETE FROM public_rooms WHERE room_id=?", (room_id,))
            db.execute("UPDATE rooms SET closed_at=? WHERE id=?", (now, room_id))
        elif room["owner_id"] not in {member["player_id"] for member in members}:
            self._revoke_invite(db, room_id, now)
            # A new owner has not chosen to publish their name in the catalog.
            db.execute("DELETE FROM public_rooms WHERE room_id=?", (room_id,))
            db.execute("UPDATE rooms SET owner_id=? WHERE id=?", (members[0]["player_id"], room_id))

    def _expire(self, db, now):
        expired = db.execute("SELECT DISTINCT room_id FROM members WHERE expires_at<=?", (now,)).fetchall()
        db.execute("DELETE FROM members WHERE expires_at<=?", (now,))
        for room in expired:
            self._membership_changed(db, room["room_id"], now)
        db.execute("DELETE FROM rooms WHERE closed_at<=?", (now - HISTORY_SECONDS,))
        db.execute("DELETE FROM invites WHERE expires_at<=? OR revoked_at<=?", (now - HISTORY_SECONDS,) * 2)
        db.execute("DELETE FROM friend_room_invites WHERE expires_at<=?", (now,))
        db.execute("""DELETE FROM players WHERE expires_at<=?
            AND NOT EXISTS (SELECT 1 FROM friend_profiles WHERE friend_profiles.player_id=players.id)
            AND NOT EXISTS (SELECT 1 FROM members WHERE members.player_id=players.id)
            AND NOT EXISTS (SELECT 1 FROM rooms WHERE rooms.owner_id=players.id)""", (now,))

    def _invite_value(self, kind, value):
        return hmac.digest(self.invite_key, f"{kind}:{value}".encode(), "sha256")

    def _invite_strings(self, invite_id):
        token = base64.urlsafe_b64encode(self._invite_value("link", invite_id)).rstrip(b"=").decode()
        bits = int.from_bytes(self._invite_value("code", invite_id)[:5], "big")
        code = "".join(ALPHABET[(bits >> shift) & 31] for shift in range(35, -1, -5))
        return token, code

    def _issue_invite(self, db, room_id, now):
        for _ in range(8):
            invite_id = uuid.uuid4().hex
            token, code = self._invite_strings(invite_id)
            result = db.execute("""INSERT INTO invites VALUES (?, ?, ?, ?, ?, NULL)
                ON CONFLICT(code_digest) DO NOTHING""",
                                (invite_id, room_id, self._invite_value("lookup-link", token),
                                 self._invite_value("lookup-code", code), now + INVITE_SECONDS))
            if result.rowcount == 1:
                return
        raise Rejected(503, "invite_retry")

    def _invitation(self, invite):
        token, code = self._invite_strings(invite["id"])
        return {"url": f"{self.origin}/online/invite/{token}",
                "code": f"{code[:4]}-{code[4:]}", "expiresAt": invite["expires_at"]}

    def profiles(self, *, disc_beta=False):
        return [self._public_profile(profile, build) for profile, build in self._profiles.values()
                if build is not None or disc_beta]

    @staticmethod
    def _public_profile(profile, build):
        return {**profile, "build": build} if "network" in profile else dict(profile)

    def _profile(self, profile_id, revision):
        profile = (self._profiles.get((profile_id, revision))
                   if isinstance(profile_id, str) and type(revision) is int else None)
        if profile is None:
            raise Rejected(409, "unsupported_profile")
        return profile

    def _room_profile(self, row):
        return self._profile(row["profile_id"], row["profile_revision"])[0]

    @staticmethod
    def _build_json(build):
        return json.dumps(build, sort_keys=True, separators=(",", ":"))

    def _room_build(self, db, room_id):
        row = db.execute("SELECT build FROM room_builds WHERE room_id=?", (room_id,)).fetchone()
        if row is None:
            raise Rejected(409, "incompatible_edition")
        return json.loads(row["build"])

    def _room_public_profile(self, db, row, room_id):
        profile, build = self._profile(row["profile_id"], row["profile_revision"])
        return self._public_profile(profile, build if build is not None else self._room_build(db, room_id))

    def _validate_room_build(self, db, room_id, body, profile):
        if self._profile(profile["id"], profile["revision"])[1] is None:
            validate_build(body, self._room_build(db, room_id))

    def _request_profile(self, body):
        profile, build = self._profile(body.get("profileId"), body.get("profileRevision"))
        validate_build(body, build, profile["titleId"])
        return profile

    def _capacity(self, db, room_id):
        row = db.execute("SELECT capacity FROM room_limits WHERE room_id=?", (room_id,)).fetchone()
        if row:
            return row["capacity"]
        room = db.execute("SELECT profile_id, profile_revision FROM rooms WHERE id=?", (room_id,)).fetchone()
        return self._room_profile(room)["capacity"]

    def _view(self, db, room_id, player_id, now):
        room = db.execute("SELECT * FROM rooms WHERE id=?", (room_id,)).fetchone()
        members = db.execute("""SELECT players.id, players.name, members.expires_at,
            ready_members.player_id IS NOT NULL AS ready FROM members
            JOIN players ON players.id=members.player_id LEFT JOIN ready_members ON ready_members.player_id=members.player_id
            WHERE room_id=? ORDER BY joined_at, players.id""",
                             (room_id,)).fetchall()
        owner = next(member for member in members if member["id"] == room["owner_id"])
        caller = next(member for member in members if member["id"] == player_id)
        listed = db.execute("SELECT 1 FROM public_rooms WHERE room_id=?", (room_id,)).fetchone() is not None
        name = db.execute("SELECT name FROM room_names WHERE room_id=?", (room_id,)).fetchone()
        description = db.execute("SELECT description FROM room_descriptions WHERE room_id=?", (room_id,)).fetchone()
        extras = db.execute("SELECT region, discord FROM room_extras WHERE room_id=?", (room_id,)).fetchone()
        view = {"id": room_id, "name": name["name"] if name else f"{owner['name']}’s room",
                "customName": name["name"] if name else None, "visibility": "public" if listed else "private",
                "description": description["description"] if description else None,
                "region": extras["region"] if extras else None,
                "discord": extras["discord"] if extras else None,
                "profile": {**self._room_public_profile(db, room, room_id),
                            "capacity": self._capacity(db, room_id)},
                "ownerId": owner["id"], "selfId": player_id, "isOwner": player_id == owner["id"],
                "generation": room["generation"],
                "serverTime": now,
                "membershipExpiresAt": caller["expires_at"],
                "voiceAvailable": self.voice is not None,
                "readyPlayers": [member["id"] for member in members if member["ready"]],
                "members": [{"id": member["id"], "name": member["name"]} for member in members]}
        if player_id == owner["id"]:
            invite = db.execute("""SELECT id, expires_at FROM invites
                WHERE room_id=? AND revoked_at IS NULL AND expires_at>?""", (room_id, now)).fetchone()
            view["invite"] = self._invitation(invite) if invite else None
        return view

    @staticmethod
    def _room_for(db, player_id):
        row = db.execute("SELECT room_id FROM members WHERE player_id=?", (player_id,)).fetchone()
        return row["room_id"] if row else None

    def _require_member(self, db, player_id, room_id):
        if self._room_for(db, player_id) != room_id:
            raise Rejected(403, "membership_inactive")
        return db.execute("SELECT * FROM rooms WHERE id=?", (room_id,)).fetchone()

    def create(self, token, body):
        shape(body, BUILD_FIELDS, ("name", "description", "capacity", "region", "discord", "password"))
        return self._create(token, self._request_profile(body), body)

    def require_catalog(self):
        if not self.public_catalog:
            raise Rejected(404, "catalog_disabled")

    def create_public(self, token, body):
        self.require_catalog()
        shape(body, (*BUILD_FIELDS, "language", "voiceExpected"),
              ("name", "description", "capacity", "region", "discord", "password"))
        profile = self._request_profile(body)
        language, expected = body["language"], body["voiceExpected"]
        if language not in ROOM_LANGUAGES or type(expected) is not bool:
            raise Rejected(400, "invalid_room_preferences")
        if expected and self.voice is None:
            raise Rejected(409, "voice_disabled")
        return self._create(token, profile, body, (language, expected))

    def _requested_capacity(self, body):
        capacity = body.get("capacity")
        if "capacity" in body and (type(capacity) is not int or not 2 <= capacity <= self.max_capacity):
            raise Rejected(400, "invalid_capacity")
        return capacity

    @staticmethod
    def _room_password(value):
        if not isinstance(value, str) or not 1 <= len(value) <= 64 or not value.strip() or not value.isprintable():
            raise Rejected(400, "invalid_room_password")
        return value.encode("utf-8")

    @staticmethod
    def _password_digest(password, salt):
        return hashlib.pbkdf2_hmac("sha256", password, salt, ROOM_PASSWORD_ROUNDS)

    def _create(self, token, profile, body, listing=None):
        region, discord = body.get("region"), body.get("discord")
        if region is not None and region not in ROOM_REGIONS:
            raise Rejected(400, "invalid_room_region")
        if discord is not None and (not isinstance(discord, str) or not DISCORD_INVITE.fullmatch(discord)):
            raise Rejected(400, "invalid_room_discord")
        password = self._room_password(body["password"]) if "password" in body else None
        password_entry = None
        if password is not None:
            salt = secrets.token_bytes(16)
            password_entry = (salt, self._password_digest(password, salt))
        capacity = self._requested_capacity(body)
        name = self._display_name(body["name"]) if body.get("name") is not None else None
        description = self._description(body.get("description"))
        with self.session(token) as (db, player, now):
            room_id = self._room_for(db, player["id"])
            if room_id is None:
                room_id = uuid.uuid4().hex
                db.execute("INSERT INTO rooms(id, owner_id, profile_id, profile_revision) VALUES (?, ?, ?, ?)",
                           (room_id, player["id"], profile["id"], profile["revision"]))
                db.execute("INSERT INTO members VALUES (?, ?, ?, ?)",
                           (player["id"], room_id, now, min(now + LEASE_SECONDS, player["expires_at"])))
                self._issue_invite(db, room_id, now)
                if self._profile(profile["id"], profile["revision"])[1] is None:
                    db.execute("INSERT INTO room_builds VALUES (?, ?)", (room_id, self._build_json(body["build"])))
                if name is not None:
                    db.execute("INSERT INTO room_names VALUES (?, ?)", (room_id, name))
                if description is not None:
                    db.execute("INSERT INTO room_descriptions VALUES (?, ?)", (room_id, description))
                if capacity is not None:
                    db.execute("INSERT INTO room_limits VALUES (?, ?)", (room_id, capacity))
                if region is not None or discord is not None:
                    db.execute("INSERT INTO room_extras VALUES (?, ?, ?)", (room_id, region, discord))
                if password_entry is not None:
                    db.execute("INSERT INTO room_passwords VALUES (?, ?, ?)", (room_id, *password_entry))
                if listing is not None:
                    db.execute("INSERT INTO public_rooms VALUES (?, ?, ?)", (room_id, *listing))
            elif listing is not None and not db.execute("SELECT 1 FROM public_rooms WHERE room_id=?", (room_id,)).fetchone():
                raise Rejected(409, "already_in_other_room")
            room = self._view(db, room_id, player["id"], now)
            if (room["profile"]["id"], room["profile"]["revision"]) != (profile["id"], profile["revision"]):
                raise Rejected(409, "already_in_other_room")
            self._validate_room_build(db, room_id, body, profile)
            return {"room": room}

    def catalog(self, token, body):
        self.require_catalog()
        shape(body, BUILD_FIELDS, ("language", "voice", "includeUnavailable", "supportsRoomPasswords"))
        profile = self._request_profile(body)
        language, voice = body.get("language"), body.get("voice")
        detailed = body.get("includeUnavailable", False)
        supports_passwords = body.get("supportsRoomPasswords", False)
        if type(detailed) is not bool or type(supports_passwords) is not bool:
            raise Rejected(400, "invalid_room_preferences")
        if language not in (None, *ROOM_LANGUAGES) or voice not in (None, "optional", "expected"):
            raise Rejected(400, "invalid_room_preferences")
        with self.session(token) as (db, player, now):
            if self.voice is None and voice is not None:
                return {"rooms": [], "more": False}
            voice_filter = None if voice is None else voice == "expected"
            profile_build = self._profile(profile["id"], profile["revision"])[1]
            room_build = self._build_json(body["build"]) if profile_build is None else None
            rows = db.execute("""SELECT rooms.id, players.name, public_rooms.language, public_rooms.voice_expected,
                       room_names.name AS room_name, COALESCE(room_limits.capacity, ?) AS room_capacity,
                       COUNT(members.player_id) AS size, room_descriptions.description, room_extras.region, room_extras.discord,
                       room_passwords.room_id IS NOT NULL AS protected
                FROM public_rooms JOIN rooms ON rooms.id=public_rooms.room_id
                JOIN players ON players.id=rooms.owner_id
                JOIN members ON members.room_id=rooms.id
                LEFT JOIN room_names ON room_names.room_id=rooms.id
                LEFT JOIN room_extras ON room_extras.room_id=rooms.id
                LEFT JOIN room_passwords ON room_passwords.room_id=rooms.id
                LEFT JOIN room_descriptions ON room_descriptions.room_id=rooms.id
                LEFT JOIN room_builds ON room_builds.room_id=rooms.id
                LEFT JOIN room_limits ON room_limits.room_id=rooms.id
                WHERE rooms.closed_at IS NULL AND rooms.profile_id=? AND rooms.profile_revision=?
                  AND (? IS NULL OR room_builds.build=?)
                  AND (? IS NULL OR public_rooms.language=?)
                  AND (? IS NULL OR public_rooms.voice_expected=?)
                  AND (? OR public_rooms.voice_expected=0)
                  AND (? OR room_passwords.room_id IS NULL)
                  AND NOT EXISTS (SELECT 1 FROM members own WHERE own.room_id=rooms.id AND own.player_id=?)
                  AND NOT EXISTS (SELECT 1 FROM room_denials WHERE room_id=rooms.id AND player_id=?)
                GROUP BY rooms.id HAVING (? OR size < room_capacity)
                ORDER BY size >= room_capacity, MIN(members.joined_at), rooms.id LIMIT ?""",
                (profile["capacity"], profile["id"], profile["revision"], room_build, room_build,
                 language, language, voice_filter, voice_filter,
                 self.voice is not None, supports_passwords, player["id"], player["id"], detailed, CATALOG_LIMIT + 1)).fetchall()
            cards = [{"id": row["id"], "name": row["room_name"] or f"{row['name']}’s room", "ownerName": row["name"],
                      "players": row["size"], "capacity": row["room_capacity"], "language": row["language"],
                      "voice": ("unavailable" if self.voice is None else
                                "expected" if row["voice_expected"] else "optional")}
                     for row in rows[:CATALOG_LIMIT]]
            if detailed:
                already_joined = self._room_for(db, player["id"]) is not None
                public_profile = self._public_profile(profile, profile_build or body["build"])
                for card, row in zip(cards, rows):
                    card.update(profile=public_profile,
                                description=row["description"], region=row["region"], discord=row["discord"],
                                requiresPassword=bool(row["protected"]),
                                joinUnavailableReason=("already_in_other_room" if already_joined else
                                                       "room_full" if card["players"] >= card["capacity"] else None))
            return {"rooms": cards, "more": len(rows) > CATALOG_LIMIT}

    def current(self, token):
        with self.session(token) as (db, player, now):
            room_id = self._room_for(db, player["id"])
            return {"room": self._view(db, room_id, player["id"], now) if room_id else None}

    def _resolve(self, db, body, now):
        if ("token" in body) == ("code" in body):
            raise Rejected(400, "invalid_invite")
        if "token" in body:
            token = body["token"]
            if not isinstance(token, str) or not TOKEN.fullmatch(token):
                raise Rejected(400, "invalid_invite")
            field, value = "token_digest", self._invite_value("lookup-link", token)
        else:
            code = body["code"]
            if not isinstance(code, str) or not CODE.fullmatch(code.strip().upper()):
                raise Rejected(400, "invalid_invite")
            field, value = "code_digest", self._invite_value("lookup-code", code.strip().upper().replace("-", ""))
        invite = db.execute(f"""SELECT invites.*, rooms.closed_at, rooms.profile_id, rooms.profile_revision,
            players.name AS owner_name,
            members.expires_at AS owner_lease FROM invites JOIN rooms ON rooms.id=invites.room_id
            JOIN players ON players.id=rooms.owner_id LEFT JOIN members ON members.player_id=rooms.owner_id
            AND members.room_id=rooms.id WHERE invites.{field}=?""", (value,)).fetchone()
        if invite is None:
            raise Rejected(404, "invite_not_found")
        if invite["revoked_at"] is not None or invite["closed_at"] is not None:
            raise Rejected(410, "invite_revoked")
        if invite["expires_at"] <= now or (invite["owner_lease"] or 0) <= now:
            raise Rejected(410, "invite_expired")
        self._room_profile(invite)
        return invite

    @staticmethod
    def _password_entry(db, room_id):
        return db.execute("SELECT salt, digest FROM room_passwords WHERE room_id=?", (room_id,)).fetchone()

    def preview(self, body, *, token=None):
        shape(body, (), ("token", "code"))
        if token is not None:
            with self.session(token) as (db, player, now):
                invite = self._resolve(db, body, now)
                self._check_admission(db, invite["room_id"], player["id"])
                profile = self._room_public_profile(db, invite, invite["room_id"])
                protected = self._password_entry(db, invite["room_id"]) is not None
        else:
            with self.lock:
                invite = self._resolve(self.db, body, int(self.clock()))
                profile = self._room_public_profile(self.db, invite, invite["room_id"])
                protected = self._password_entry(self.db, invite["room_id"]) is not None
        return {"profile": profile, "ownerName": invite["owner_name"], "requiresPassword": protected,
                "expiresAt": invite["expires_at"], "code": self._invitation(invite)["code"]}

    def join(self, token, body):
        shape(body, BUILD_FIELDS, ("token", "code", "password"))
        profile = self._request_profile(body)
        with self.session(token) as (db, player, now):
            invite = self._resolve(db, body, now)
            if (invite["profile_id"], invite["profile_revision"]) != (profile["id"], profile["revision"]):
                raise Rejected(409, "incompatible_edition")
            self._validate_room_build(db, invite["room_id"], body, profile)
            return self._join_room(db, player, invite["room_id"], now, body.get("password"))

    def join_public(self, token, room_id, body):
        self.require_catalog()
        shape(body, BUILD_FIELDS, ("password",))
        profile = self._request_profile(body)
        with self.session(token) as (db, player, now):
            listing = db.execute("""SELECT public_rooms.voice_expected FROM public_rooms
                JOIN rooms ON rooms.id=public_rooms.room_id WHERE rooms.id=? AND rooms.closed_at IS NULL
                    AND rooms.profile_id=? AND rooms.profile_revision=?""",
                (room_id, profile["id"], profile["revision"])).fetchone()
            if listing is None or (listing["voice_expected"] and self.voice is None):
                raise Rejected(404, "public_room_unavailable")
            self._validate_room_build(db, room_id, body, profile)
            return self._join_room(db, player, room_id, now, body.get("password"))

    def _join_room(self, db, player, room_id, now, password):
        self._check_admission(db, room_id, player["id"])
        current = self._room_for(db, player["id"])
        if current is not None and current != room_id:
            raise Rejected(409, "already_in_other_room")
        if current is None:
            count = db.execute("SELECT COUNT(*) FROM members WHERE room_id=?", (room_id,)).fetchone()[0]
            if count >= self._capacity(db, room_id):
                raise Rejected(409, "room_full")
            entry = self._password_entry(db, room_id)
            if entry is not None:
                if password is None:
                    raise Rejected(403, "room_password_required")
                digest = self._password_digest(self._room_password(password), entry["salt"])
                if not hmac.compare_digest(digest, entry["digest"]):
                    raise Rejected(403, "room_password_incorrect")
            db.execute("INSERT INTO members VALUES (?, ?, ?, ?)",
                       (player["id"], room_id, now, min(now + LEASE_SECONDS, player["expires_at"])))
            self._reset_transport(db, room_id)
        return {"room": self._view(db, room_id, player["id"], now)}

    @staticmethod
    def _check_admission(db, room_id, player_id):
        if db.execute("SELECT 1 FROM room_denials WHERE room_id=? AND player_id=? LIMIT 1",
                      (room_id, player_id)).fetchone():
            raise Rejected(403, "admission_denied")

    def unlist(self, token, room_id):
        with self.session(token) as (db, player, now):
            room = self._require_member(db, player["id"], room_id)
            if room["owner_id"] != player["id"]:
                raise Rejected(403, "owner_required")
            db.execute("DELETE FROM public_rooms WHERE room_id=?", (room_id,))
            return {"room": self._view(db, room_id, player["id"], now)}

    def heartbeat(self, token, room_id):
        with self.session(token) as (db, player, now):
            self._require_member(db, player["id"], room_id)
            db.execute("UPDATE members SET expires_at=? WHERE player_id=?",
                       (min(now + LEASE_SECONDS, player["expires_at"]), player["id"]))
            db.execute("UPDATE friend_profiles SET seen_at=? WHERE player_id=? AND seen_at<=?",
                       (now, player["id"], now - 15))
            return {"room": self._view(db, room_id, player["id"], now)}

    def set_ready(self, token, room_id, body):
        shape(body, ("ready",))
        if type(body["ready"]) is not bool:
            raise Rejected(400, "invalid_ready")
        with self.session(token) as (db, player, now):
            actor = player["id"]
            self._require_member(db, actor, room_id)
            if body["ready"]:
                db.execute("INSERT OR IGNORE INTO ready_members VALUES (?)", (actor,))
            else:
                db.execute("DELETE FROM ready_members WHERE player_id=?", (actor,))
            return {"room": self._view(db, room_id, actor, now)}

    def edit_room(self, token, room_id, body):
        shape(body, ("name",), ("listed", "capacity", "description"))
        name = self._display_name(body["name"]) if body["name"] is not None else None
        description = self._description(body.get("description"))
        capacity = self._requested_capacity(body)
        if "listed" in body:
            self.require_catalog()
            if type(body["listed"]) is not bool:
                raise Rejected(400, "invalid_room_preferences")
        with self.session(token) as (db, player, now):
            room = self._require_member(db, player["id"], room_id)
            if room["owner_id"] != player["id"]:
                raise Rejected(403, "owner_required")
            if capacity is not None:
                count = db.execute("SELECT COUNT(*) FROM members WHERE room_id=?", (room_id,)).fetchone()[0]
                if capacity < count:
                    raise Rejected(409, "capacity_below_members")
                db.execute("""INSERT INTO room_limits VALUES (?, ?)
                    ON CONFLICT(room_id) DO UPDATE SET capacity=excluded.capacity""", (room_id, capacity))
            if name is None:
                db.execute("DELETE FROM room_names WHERE room_id=?", (room_id,))
            else:
                db.execute("""INSERT INTO room_names VALUES (?, ?)
                    ON CONFLICT(room_id) DO UPDATE SET name=excluded.name""", (room_id, name))
            if "description" in body:
                if description is None:
                    db.execute("DELETE FROM room_descriptions WHERE room_id=?", (room_id,))
                else:
                    db.execute("""INSERT INTO room_descriptions VALUES (?, ?)
                        ON CONFLICT(room_id) DO UPDATE SET description=excluded.description""", (room_id, description))
            if body.get("listed") is True:
                db.execute("INSERT OR IGNORE INTO public_rooms VALUES (?, 'any', 0)", (room_id,))
            elif body.get("listed") is False:
                db.execute("DELETE FROM public_rooms WHERE room_id=?", (room_id,))
            return {"room": self._view(db, room_id, player["id"], now)}

    def leave(self, token, room_id):
        with self.session(token) as (db, player, now):
            if self._room_for(db, player["id"]) == room_id:
                self._remove_member(db, room_id, player["id"], now)

    def _remove_member(self, db, room_id, player_id, now):
        db.execute("DELETE FROM members WHERE room_id=? AND player_id=?", (room_id, player_id))
        self._membership_changed(db, room_id, now)

    @staticmethod
    def _target(player_id):
        if not isinstance(player_id, str) or not RUN_ID.fullmatch(player_id):
            raise Rejected(400, "invalid_player")
        return player_id

    def kick(self, token, room_id, body):
        shape(body, ("playerId",))
        target = self._target(body["playerId"])
        with self.session(token) as (db, player, now):
            actor = player["id"]
            room = self._require_member(db, actor, room_id)
            if room["owner_id"] != actor:
                raise Rejected(403, "owner_required")
            if target == actor:
                raise Rejected(400, "invalid_player")
            if not db.execute("SELECT 1 FROM room_exclusions WHERE room_id=? AND player_id=?",
                              (room_id, target)).fetchone():
                self._require_member(db, target, room_id)
                if db.execute("SELECT COUNT(*) FROM room_exclusions WHERE room_id=?",
                              (room_id,)).fetchone()[0] >= MODERATION_LIMIT:
                    raise Rejected(409, "moderation_limit")
                db.execute("INSERT INTO room_exclusions VALUES (?, ?)", (room_id, target))
                self._remove_member(db, room_id, target, now)
            return {"room": self._view(db, room_id, actor, now)}

    def block(self, token, room_id, body):
        shape(body, ("playerId",))
        target = self._target(body["playerId"])
        with self.session(token) as (db, player, now):
            actor = player["id"]
            if target == actor:
                raise Rejected(400, "invalid_player")
            current = self._room_for(db, actor)
            if db.execute("SELECT 1 FROM player_blocks WHERE blocker_id=? AND blocked_id=?",
                          (actor, target)).fetchone():
                if current is not None and current != room_id:
                    raise Rejected(403, "membership_inactive")
                return {"room": self._view(db, room_id, actor, now) if current else None}
            room = self._require_member(db, actor, room_id)
            self._require_member(db, target, room_id)
            if db.execute("SELECT COUNT(*) FROM player_blocks WHERE blocker_id=?",
                          (actor,)).fetchone()[0] >= MODERATION_LIMIT:
                raise Rejected(409, "moderation_limit")
            db.execute("INSERT INTO player_blocks VALUES (?, ?)", (actor, target))
            db.execute("DELETE FROM friendships WHERE low_id=? AND high_id=?", tuple(sorted((actor, target))))
            db.execute("DELETE FROM friend_room_invites WHERE (sender_id=? AND recipient_id=?) OR (sender_id=? AND recipient_id=?)",
                       (actor, target, target, actor))
            removed = target if room["owner_id"] == actor else actor
            self._remove_member(db, room_id, removed, now)
            return {"room": self._view(db, room_id, actor, now) if removed == target else None}

    def blocked_players(self, token):
        with self.session(token) as (db, player, _):
            rows = db.execute("""SELECT players.id, players.name FROM player_blocks
                JOIN players ON players.id=player_blocks.blocked_id WHERE blocker_id=?
                ORDER BY players.name, players.id""", (player["id"],)).fetchall()
            return {"players": [dict(row) for row in rows]}

    def unblock(self, token, target):
        target = self._target(target)
        with self.session(token) as (db, player, _):
            db.execute("DELETE FROM player_blocks WHERE blocker_id=? AND blocked_id=?", (player["id"], target))


    def invite(self, token, room_id, *, replace):
        with self.session(token) as (db, player, now):
            room = self._require_member(db, player["id"], room_id)
            if room["owner_id"] != player["id"]:
                raise Rejected(403, "owner_required")
            self._revoke_invite(db, room_id, now)
            if replace:
                self._issue_invite(db, room_id, now)
            return {"room": self._view(db, room_id, player["id"], now)}

    def voice_token(self, token, room_id):
        with self.session(token) as (db, player, now):
            self._require_member(db, player["id"], room_id)
            if self.voice is None:
                raise Rejected(404, "voice_disabled")
            member = db.execute("SELECT expires_at FROM members WHERE player_id=?", (player["id"],)).fetchone()
            expires = min(now + VOICE_TOKEN_SECONDS, member["expires_at"])
            active = db.execute("SELECT identity FROM room_voice WHERE room_id=? AND player_id=? AND revoked_at IS NULL",
                                (room_id, player["id"])).fetchone()
            identity = active["identity"] if active is not None else uuid.uuid4().hex
            db.execute("""INSERT INTO room_voice(identity, room_id, player_id, token_expires_at) VALUES (?, ?, ?, ?)
                ON CONFLICT(identity) DO UPDATE SET token_expires_at=excluded.token_expires_at""",
                       (identity, room_id, player["id"], expires))
            return {"url": self.voice.url, "token": self.voice.token(room_id, identity, now, expires, player["name"]),
                    "expiresAt": expires}

    def leave_voice(self, token, room_id):
        with self.session(token) as (db, player, now):
            self._require_member(db, player["id"], room_id)
            db.execute("UPDATE room_voice SET revoked_at=? WHERE room_id=? AND player_id=? AND revoked_at IS NULL",
                       (now, room_id, player["id"]))

    def voice_removals(self):
        with self.transaction() as db:
            now = int(self.clock())
            self._expire(db, now)
            pending = db.execute("""SELECT room_id, identity FROM room_voice
                WHERE revoked_at IS NOT NULL AND next_removal_at<=?
                ORDER BY next_removal_at, revoked_at LIMIT 8""", (now,)).fetchall()
            db.executemany("UPDATE room_voice SET next_removal_at=? WHERE identity=?",
                           ((now + REAPER_INTERVAL, row["identity"]) for row in pending))
            return [(row["room_id"], row["identity"], now) for row in pending]

    def complete_voice_removal(self, identity, now):
        with self.transaction() as db:
            # Retry removal while the last issued admission token could still be presented.
            db.execute("DELETE FROM room_voice WHERE identity=? AND revoked_at IS NOT NULL AND token_expires_at<=?",
                       (identity, now))

    def _transport_members(self, db, player_id, room_id, generation):
        room = self._require_member(db, player_id, room_id)
        if self._room_profile(room).get("network", "system_link") != "system_link":
            raise Rejected(409, "transport_not_applicable")
        if type(generation) is not int or generation < 0:
            raise Rejected(400, "invalid_generation")
        if room["generation"] != generation:
            raise Rejected(409, "stale_generation")
        members = db.execute("SELECT player_id, expires_at FROM members WHERE room_id=? ORDER BY player_id",
                             (room_id,)).fetchall()
        if len(members) < 2:
            raise Rejected(409, "waiting_for_peer")
        return room, members

    def prepare(self, token, room_id, body):
        shape(body, ("profileId", "profileRevision", "build", "generation"), ("runId", "newLaunch"))
        profile = self._request_profile(body)
        run_id = body.get("runId")
        new_launch = body.get("newLaunch", False)
        if ("runId" in body and (not isinstance(run_id, str) or not RUN_ID.fullmatch(run_id))
                or type(new_launch) is not bool or new_launch and run_id is None):
            raise Rejected(400, "invalid_run")
        with self.session(token) as (db, player, now):
            room, members = self._transport_members(db, player["id"], room_id, body["generation"])
            if (room["profile_id"], room["profile_revision"]) != (profile["id"], profile["revision"]):
                raise Rejected(409, "incompatible_edition")
            self._validate_room_build(db, room_id, body, profile)
            actor = player["id"]
            generation = room["generation"]
            previous = db.execute("SELECT run_id FROM transport WHERE room_id=? AND player_id=?",
                                  (room_id, player["id"])).fetchone()
            if previous is not None and previous["run_id"] != run_id:
                # Only a new launch can replace the prior run and invalidate both descriptions.
                if not new_launch:
                    raise Rejected(409, "transport_replaced")
                self._reset_transport(db, room_id)
                generation += 1
            db.execute("INSERT OR IGNORE INTO transport(room_id, player_id, run_id) VALUES (?, ?, ?)",
                       (room_id, player["id"], run_id))
            if new_launch:
                db.execute("INSERT OR IGNORE INTO ready_members VALUES (?)", (player["id"],))
            expires = min(now + TURN_SECONDS, *(member["expires_at"] for member in members))
            suffix = self._invite_value("turn", f"{room_id}:{generation}:{player['id']}")[:16].hex()
            username = f"{expires}:{suffix}"
            credential = base64.b64encode(hmac.digest(self.turn_secret, username.encode(), "sha1")).decode()
            config = {"generation": generation, "backend": "libdatachannel", "icePolicy": "auto", "expiresAt": expires,
                      "iceServers": [{"urls": [self.stun_url]},
                                     {"urls": [self.turn_url], "username": username, "credential": credential}]}
            if len(members) == 2:
                config["role"] = "offer" if room["owner_id"] == actor else "answer"
            else:
                config["peers"] = [{"id": member["player_id"], "role": self._edge_role(actor, member["player_id"])}
                                   for member in members if member["player_id"] != actor]
            return config

    @staticmethod
    def _edge_role(actor, peer):
        return "offer" if actor < peer else "answer"

    def restart(self, token, room_id, body):
        shape(body, ("generation",))
        with self.session(token) as (db, player, _):
            room, _ = self._transport_members(db, player["id"], room_id, body["generation"])
            self._reset_transport(db, room_id)
            return {"generation": room["generation"] + 1}

    @staticmethod
    def _validate_sdp(description):
        if description is not None and (not isinstance(description, str) or not description.isascii() or
                not 0 < len(description) <= MAX_SDP_BYTES or not description.startswith(("v=0\r\n", "v=0\n")) or
                any(ord(char) < 32 and char not in "\r\n\t" or ord(char) == 127 for char in description)):
            raise Rejected(400, "invalid_sdp")

    def sdp(self, token, room_id, generation, description=None):
        self._validate_sdp(description)
        with self.session(token) as (db, player, _):
            room, members = self._transport_members(db, player["id"], room_id, generation)
            if len(members) != 2:
                raise Rejected(409, "peer_required")
            rows = db.execute("SELECT player_id, sdp FROM transport WHERE room_id=?", (room_id,)).fetchall()
            prepared = {row["player_id"]: row["sdp"] for row in rows}
            if player["id"] not in prepared:
                raise Rejected(409, "transport_not_prepared")
            if description is None:
                return {"generation": generation,
                        "sdp": next((sdp for player_id, sdp in prepared.items() if player_id != player["id"]), None)}
            if player["id"] != room["owner_id"] and not prepared.get(room["owner_id"]):
                raise Rejected(409, "waiting_for_offer")
            previous = prepared[player["id"]]
            if previous is not None and previous != description:
                raise Rejected(409, "description_already_set")
            db.execute("UPDATE transport SET sdp=? WHERE room_id=? AND player_id=?",
                       (description, room_id, player["id"]))
            return {"generation": generation}

    def peer_sdp(self, token, room_id, peer, generation, description=None):
        self._validate_sdp(description)
        with self.session(token) as (db, player, _):
            actor = player["id"]
            _, members = self._transport_members(db, actor, room_id, generation)
            if len(members) == 2:
                raise Rejected(409, "peer_not_required")
            if peer == actor or peer not in {member["player_id"] for member in members}:
                raise Rejected(403, "peer_unavailable")
            if not db.execute("SELECT 1 FROM transport WHERE room_id=? AND player_id=?", (room_id, actor)).fetchone():
                raise Rejected(409, "transport_not_prepared")
            remote = db.execute("""SELECT sdp FROM peer_descriptions
                WHERE room_id=? AND sender=? AND recipient=?""", (room_id, peer, actor)).fetchone()
            if description is None:
                return {"generation": generation, "sdp": remote["sdp"] if remote else None}
            if self._edge_role(actor, peer) == "answer" and remote is None:
                raise Rejected(409, "waiting_for_offer")
            previous = db.execute("""SELECT sdp FROM peer_descriptions
                WHERE room_id=? AND sender=? AND recipient=?""", (room_id, actor, peer)).fetchone()
            if previous is not None and previous["sdp"] != description:
                raise Rejected(409, "description_already_set")
            db.execute("INSERT OR IGNORE INTO peer_descriptions VALUES (?, ?, ?, ?)",
                       (room_id, actor, peer, description))
            return {"generation": generation}
