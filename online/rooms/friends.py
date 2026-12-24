"""Consent-based BoxForever friendships, presence and targeted room invitations."""

import hashlib
import re
import secrets
import uuid

from .model import ALPHABET, BUILD_FIELDS, Rejected, SESSION_SECONDS, TOKEN, shape


CODE = re.compile(rf"[{ALPHABET}]{{4}}(?:-?[{ALPHABET}]{{4}}){{3}}")
PRESENCE_SECONDS = 75
REQUEST_SECONDS = 30 * 86400
INVITE_SECONDS = 600
FRIEND_LIMIT = 100
INBOX_LIMIT = 30


class Friends:
    def __init__(self, rooms):
        self.rooms = rooms

    @staticmethod
    def _device_digest(key):
        if not isinstance(key, str) or not TOKEN.fullmatch(key):
            raise Rejected(400, "invalid_friends_device")
        return hashlib.sha256(key.encode("ascii")).digest()

    def enroll(self, token, body):
        shape(body, ("deviceKey",))
        digest = self._device_digest(body["deviceKey"])
        with self.rooms.session(token) as (db, player, now):
            actor = player["id"]
            profile = db.execute("SELECT device_digest FROM friend_profiles WHERE player_id=?", (actor,)).fetchone()
            if profile:
                if profile["device_digest"] != digest:
                    raise Rejected(409, "friends_device_exists")
            else:
                if db.execute("SELECT 1 FROM friend_profiles WHERE device_digest=?", (digest,)).fetchone():
                    raise Rejected(409, "friends_device_exists")
                code = "".join(secrets.choice(ALPHABET) for _ in range(16))
                db.execute("INSERT INTO friend_profiles(player_id, code, device_digest) VALUES (?, ?, ?)",
                           (actor, code, digest))
            return self._snapshot(db, player, now, heartbeat=True)

    def renew(self, body):
        shape(body, ("deviceKey",))
        digest = self._device_digest(body["deviceKey"])
        with self.rooms.transaction() as db:
            profile = db.execute("SELECT player_id FROM friend_profiles WHERE device_digest=?", (digest,)).fetchone()
            if profile is None:
                raise Rejected(401, "friends_device_unknown")
            return self._renew_for(db, profile["player_id"])

    def _renew_for(self, db, player_id):
        now = int(self.rooms.clock())
        self.rooms._expire(db, now)
        token = secrets.token_urlsafe(32)
        db.execute("UPDATE players SET token_digest=?, expires_at=? WHERE id=?",
                   (hashlib.sha256(token.encode("ascii")).digest(), now + SESSION_SECONDS, player_id))
        return {"token": token, "expiresAt": now + SESSION_SECONDS}

    def recovery_key(self, token, body):
        shape(body, ())
        with self.rooms.session(token) as (db, player, _):
            actor = player["id"]
            self._profile(db, actor)
            key = secrets.token_urlsafe(32)
            db.execute("""INSERT INTO friend_recovery VALUES (?, ?)
                ON CONFLICT(player_id) DO UPDATE SET digest=excluded.digest""", (actor, self._device_digest(key)))
            return {"recoveryKey": key}

    def restore(self, body):
        shape(body, ("recoveryKey", "deviceKey"))
        recovery_digest = self._device_digest(body["recoveryKey"])
        device_digest = self._device_digest(body["deviceKey"])
        with self.rooms.transaction() as db:
            profile = db.execute("SELECT player_id FROM friend_recovery WHERE digest=?", (recovery_digest,)).fetchone()
            if profile is None:
                raise Rejected(401, "friends_recovery_invalid")
            actor = profile["player_id"]
            if db.execute("SELECT 1 FROM friend_profiles WHERE device_digest=?", (device_digest,)).fetchone():
                raise Rejected(409, "friends_device_exists")
            db.execute("UPDATE friend_profiles SET device_digest=?, seen_at=0 WHERE player_id=?", (device_digest, actor))
            db.execute("DELETE FROM friend_recovery WHERE player_id=?", (actor,))
            return self._renew_for(db, actor)

    def state(self, token, body):
        shape(body, (), ("showPresence",))
        if "showPresence" in body and type(body["showPresence"]) is not bool:
            raise Rejected(400, "invalid_friends_presence")
        with self.rooms.session(token) as (db, player, now):
            self._profile(db, player["id"])
            if "showPresence" in body:
                db.execute("UPDATE friend_profiles SET show_presence=? WHERE player_id=?",
                           (body["showPresence"], player["id"]))
            return self._snapshot(db, player, now, heartbeat=True)

    def _snapshot(self, db, player, now, *, heartbeat=False):
        actor = player["id"]
        if heartbeat:
            db.execute("UPDATE friend_profiles SET seen_at=? WHERE player_id=?", (now, actor))
        db.execute("""DELETE FROM friendships WHERE accepted=0 AND requested_at<=?
            AND (low_id=? OR high_id=?)""", (now - REQUEST_SECONDS, actor, actor))
        profile = self._profile(db, actor)
        peers = db.execute("""SELECT players.id, players.name, friendships.accepted, friendships.requester_id,
                   friend_profiles.seen_at, friend_profiles.show_presence, members.room_id
            FROM friendships
            JOIN friend_profiles ON friend_profiles.player_id=CASE WHEN low_id=? THEN high_id ELSE low_id END
            JOIN players ON players.id=friend_profiles.player_id
            LEFT JOIN members ON members.player_id=players.id
            WHERE low_id=? OR high_id=? ORDER BY players.name COLLATE NOCASE, players.id""",
                           (actor, actor, actor)).fetchall()
        entries = []
        for peer in peers:
            if self._blocked(db, actor, peer["id"]):
                continue
            relation = ("friend" if peer["accepted"] else
                        "outgoing" if peer["requester_id"] == actor else "incoming")
            presence = "offline"
            if relation == "friend" and peer["show_presence"] and peer["seen_at"] > now - PRESENCE_SECONDS:
                presence = "in_room" if peer["room_id"] is not None else "online"
            entries.append({"id": peer["id"], "name": peer["name"], "relation": relation, "presence": presence})
        invites = db.execute("""SELECT friend_room_invites.id, sender_id, friend_room_invites.expires_at, rooms.id AS room_id,
                    rooms.profile_id, rooms.profile_revision, players.name
            FROM friend_room_invites JOIN rooms ON rooms.id=room_id AND rooms.owner_id=sender_id
            JOIN players ON players.id=sender_id
            WHERE recipient_id=? AND friend_room_invites.expires_at>? AND rooms.closed_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM members WHERE members.player_id=recipient_id AND members.room_id=rooms.id)
            ORDER BY friend_room_invites.expires_at DESC LIMIT ?""", (actor, now, INBOX_LIMIT)).fetchall()
        accepted = {entry["id"] for entry in entries if entry["relation"] == "friend"}
        return {"name": player["name"], "code": "-".join(profile["code"][i:i+4] for i in range(0, 16, 4)),
                "showPresence": bool(profile["show_presence"]), "players": entries,
                "invites": [self._invite_card(db, invite) for invite in invites if invite["sender_id"] in accepted]}

    @staticmethod
    def _profile(db, actor):
        profile = db.execute("SELECT * FROM friend_profiles WHERE player_id=?", (actor,)).fetchone()
        if profile is None:
            raise Rejected(409, "friends_profile_required")
        return profile

    @staticmethod
    def _pair(actor, target):
        return tuple(sorted((actor, target)))

    @staticmethod
    def _blocked(db, actor, target):
        return db.execute("""SELECT 1 FROM player_blocks
            WHERE (blocker_id=? AND blocked_id=?) OR (blocker_id=? AND blocked_id=?)""",
                          (actor, target, target, actor)).fetchone() is not None

    def _accepted(self, db, actor, peer):
        return not self._blocked(db, actor, peer) and db.execute(
            "SELECT 1 FROM friendships WHERE low_id=? AND high_id=? AND accepted=1",
            self._pair(actor, peer)).fetchone() is not None

    def request(self, token, body):
        shape(body, ("code",))
        code = body["code"]
        if not isinstance(code, str) or not CODE.fullmatch(code.strip().upper()):
            raise Rejected(400, "invalid_friend_code")
        code = code.strip().upper().replace("-", "")
        with self.rooms.session(token) as (db, player, now):
            actor = player["id"]
            self._profile(db, actor)
            peer = db.execute("SELECT player_id FROM friend_profiles WHERE code=?", (code,)).fetchone()
            if peer is None or peer["player_id"] == actor or self._blocked(db, actor, peer["player_id"]):
                raise Rejected(404, "friend_unavailable")
            target = peer["player_id"]
            pair = self._pair(actor, target)
            entry = db.execute("""SELECT 1 FROM friendships WHERE low_id=? AND high_id=?
                AND (accepted=1 OR requested_at>?)""", (*pair, now - REQUEST_SECONDS)).fetchone()
            if entry is None:
                for participant in pair:
                    db.execute("""DELETE FROM friendships WHERE accepted=0 AND requested_at<=?
                        AND (low_id=? OR high_id=?)""", (now - REQUEST_SECONDS, participant, participant))
                    count = db.execute("SELECT COUNT(*) FROM friendships WHERE low_id=? OR high_id=?",
                                       (participant, participant)).fetchone()[0]
                    if count >= FRIEND_LIMIT:
                        raise Rejected(409, "friend_list_full")
                db.execute("INSERT INTO friendships VALUES (?, ?, ?, ?, 0)", (*pair, actor, now))
            return self._snapshot(db, player, now)

    def relationship(self, token, body, *, accept):
        shape(body, ("playerId",))
        target = self.rooms._target(body["playerId"])
        with self.rooms.session(token) as (db, player, now):
            actor = player["id"]
            self._profile(db, actor)
            pair = self._pair(actor, target)
            if accept:
                if self._blocked(db, actor, target) or not db.execute("""UPDATE friendships SET accepted=1
                    WHERE low_id=? AND high_id=? AND requester_id=? AND (accepted=1 OR requested_at>?)""",
                    (*pair, target, now - REQUEST_SECONDS)).rowcount:
                    raise Rejected(404, "friend_unavailable")
            else:
                db.execute("DELETE FROM friendships WHERE low_id=? AND high_id=?", pair)
                db.execute("""DELETE FROM friend_room_invites
                    WHERE (sender_id=? AND recipient_id=?) OR (sender_id=? AND recipient_id=?)""",
                           (actor, target, target, actor))
            return self._snapshot(db, player, now)

    def send_invite(self, token, body):
        shape(body, ("playerId", "roomId"))
        target = self.rooms._target(body["playerId"])
        room_id = self.rooms._target(body["roomId"])
        with self.rooms.session(token) as (db, player, now):
            sender = player["id"]
            room = self.rooms._require_member(db, sender, room_id)
            if room["owner_id"] != sender:
                raise Rejected(403, "owner_required")
            if not self._accepted(db, sender, target):
                raise Rejected(404, "friend_unavailable")
            self.rooms._check_admission(db, room_id, target)
            if self.rooms._room_for(db, target) == room_id:
                raise Rejected(409, "friend_in_room")
            size = db.execute("SELECT COUNT(*) FROM members WHERE room_id=?", (room_id,)).fetchone()[0]
            if size >= self.rooms._capacity(db, room_id):
                raise Rejected(409, "room_full")
            db.execute("""INSERT INTO friend_room_invites VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (room_id, sender_id, recipient_id) DO UPDATE SET expires_at=excluded.expires_at""",
                       (uuid.uuid4().hex, room_id, sender, target, now + INVITE_SECONDS))
            return {"sent": True}

    def _invite_card(self, db, invite):
        room_id = invite["room_id"]
        return {"id": invite["id"], "senderName": invite["name"], "expiresAt": invite["expires_at"],
                "profile": self.rooms._room_public_profile(db, invite, room_id),
                "requiresPassword": self.rooms._password_entry(db, room_id) is not None}

    def answer_invite(self, token, body, *, join):
        shape(body, ("inviteId", *BUILD_FIELDS) if join else ("inviteId",), ("password",) if join else ())
        invite_id = self.rooms._target(body["inviteId"])
        with self.rooms.session(token) as (db, player, now):
            actor = player["id"]
            if not join:
                db.execute("DELETE FROM friend_room_invites WHERE id=? AND recipient_id=?", (invite_id, actor))
                return self._snapshot(db, player, now)
            invite = db.execute("""SELECT friend_room_invites.*, rooms.profile_id, rooms.profile_revision
                FROM friend_room_invites JOIN rooms ON rooms.id=room_id
                WHERE friend_room_invites.id=? AND recipient_id=? AND expires_at>?
                  AND rooms.closed_at IS NULL AND rooms.owner_id=sender_id""", (invite_id, actor, now)).fetchone()
            if invite is None or not self._accepted(db, actor, invite["sender_id"]):
                raise Rejected(404, "friend_invite_unavailable")
            room_id = invite["room_id"]
            profile = self.rooms._request_profile(body)
            if (invite["profile_id"], invite["profile_revision"]) != (profile["id"], profile["revision"]):
                raise Rejected(409, "incompatible_edition")
            self.rooms._validate_room_build(db, room_id, body, profile)
            return self.rooms._join_room(db, player, room_id, now, body.get("password"))
