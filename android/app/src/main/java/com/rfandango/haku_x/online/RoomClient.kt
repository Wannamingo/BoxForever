package com.rfandango.haku_x.online

import android.content.Context
import android.util.Base64
import com.rfandango.haku_x.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.SecureRandom

internal class RoomFailure(val code: String) : IOException(code)

internal data class RoomProfile(
  val id: String, val revision: Int, val titleId: Long, val title: String, val edition: String,
  val xboxLive: Boolean, val xbeRevision: Long?, val xbeSha256: String?, val titleUpdate: Long?,
  val matchLocalDisc: Boolean = false,
) {
  companion object {
    val halo2 = RoomProfile("halo2-usa-europe-base", 1, 0x4D530064L, "Halo 2", "USA / Europe",
      false, 3, "03215919bb7163259257d361f4c7bf802a7ab12aa85e2689436369b5c427935d", null)

    fun read(value: JSONObject): RoomProfile {
      val id = value.getString("id")
      val version = value.getInt("revision")
      if (id == halo2.id && version == halo2.revision) return halo2
      val mode = value.getString("network")
      val gameId = value.getString("titleId")
      if (!id.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")) || version < 1 ||
        mode !in setOf("system_link", "xbox_live") || !gameId.matches(Regex("[A-F0-9]{8}"))) {
        throw RoomFailure("unsupported_profile")
      }
      if (id.startsWith("beta-disc-") && value.has("build") && value.isNull("build")) {
        return RoomProfile(id, version, gameId.toLong(16), value.getString("title"), value.getString("edition"),
          mode == "xbox_live", null, null, null, matchLocalDisc = true)
      }
      val build = value.getJSONObject("build")
      val digest = build.getString("xbeSha256")
      if (build.optString("titleId") != gameId || !digest.matches(Regex("[a-f0-9]{64}"))) {
        throw RoomFailure("unsupported_profile")
      }
      return RoomProfile(id, version, gameId.toLong(16), value.getString("title"), value.getString("edition"),
        mode == "xbox_live", build.getLong("xbeRevision"), digest,
        if (build.isNull("titleUpdate")) null else build.getLong("titleUpdate"))
    }
  }
}

internal data class RoomInvite(
  val owner: String, val title: String, val profile: RoomProfile = RoomProfile.halo2,
  val requiresPassword: Boolean = false,
)
internal data class RoomLink(val code: String, val url: String)
internal data class RoomPlayer(val id: String, val name: String)
internal data class OnlineRoom(
  val id: String, val ownerId: String, val members: List<RoomPlayer>, val generation: Long,
  val leaseSeconds: Long, val link: RoomLink?, val voiceAvailable: Boolean = false,
  val listed: Boolean = false, val isOwner: Boolean = false, val selfId: String? = null,
  val gameTitle: String = "Halo 2", val capacity: Int = 2,
  val customName: String? = null, val readyPlayers: Set<String>? = null,
  val profile: RoomProfile = RoomProfile.halo2,
  val description: String? = null,
  val region: String? = null, val discord: String? = null,
)
internal data class CatalogOptions(val voiceAvailable: Boolean)
internal data class RoomOptions(
  val catalog: CatalogOptions?, val moderation: Boolean, val roomSettings: Boolean, val maxCapacity: Int,
  val profiles: List<RoomProfile> = listOf(RoomProfile.halo2),
  val roomDetails: Boolean = false,
  val capacityOnCreate: Boolean = false,
  val roomExtras: Boolean = false,
  val friends: Boolean = false,
)
internal data class CatalogRoom(
  val id: String, val name: String, val owner: String, val players: Int,
  val capacity: Int, val language: String, val voice: String,
  val profile: RoomProfile? = null, val description: String? = null, val unavailableReason: String? = null,
  val region: String? = null, val discord: String? = null, val requiresPassword: Boolean = false,
)
internal class RoomCreation(
  val name: String, val description: String, val capacity: Int?,
  val region: String?, val discord: String?, val password: String?,
)

internal data class CatalogPage(val rooms: List<CatalogRoom>, val more: Boolean)

internal class RoomClient(context: Context) : RoomMembership.Directory {
  private val prefs = context.getSharedPreferences("online_private_rooms", Context.MODE_PRIVATE)
  val isEnabled get() = origin.isNotEmpty()

  override var rememberedRoomId: String?
    get() = prefs.getString("room", null)
    set(value) {
      if (value != rememberedRoomId) prefs.edit().putString("room", value).apply()
    }

  // Observing or renewing a room must never implicitly mint another identity.
  override fun current(): OnlineRoom? = prefs.getString("token", null)?.let {
    request("GET", "/v1/rooms/current", null, it).room()
  }
  fun create(build: JSONObject, details: RoomCreation): OnlineRoom =
    authorized("POST", "/v1/rooms", roomDetails(build, details)).room()!!

  private fun roomDetails(build: JSONObject, details: RoomCreation): JSONObject =
    JSONObject(build.toString()).apply {
      if (details.name.isNotBlank()) put("name", details.name.trim())
      if (details.description.isNotBlank()) put("description", details.description.trim())
      put("capacity", details.capacity)
      put("region", details.region)
      put("discord", details.discord)
      put("password", details.password)
    }

  fun options(): RoomOptions {
    val data = request("GET", "/v1/profiles?betaDisc=1", null, null)
    val profiles = data.getJSONArray("profiles")
    return RoomOptions(data.optJSONObject("catalog")?.let { CatalogOptions(it.optBoolean("voiceAvailable")) },
      data.optBoolean("moderation"), data.optBoolean("roomSettings"), data.optInt("maxRoomCapacity", 2).coerceIn(2, 4),
      (0 until profiles.length()).map { RoomProfile.read(profiles.getJSONObject(it)) },
      data.optBoolean("roomDetails"), data.optBoolean("capacityOnCreate"), data.optBoolean("roomExtras"),
      data.optBoolean("friends"))
  }

  fun catalog(build: JSONObject, language: String?, voice: String?, includeUnavailable: Boolean = false,
    roomExtras: Boolean = false): CatalogPage {
    val filter = JSONObject(build.toString()).put("language", language).put("voice", voice)
    if (includeUnavailable) filter.put("includeUnavailable", true)
    if (roomExtras) filter.put("supportsRoomPasswords", true)
    val response = authorized("POST", "/v1/rooms/catalog", filter)
    val entries = response.getJSONArray("rooms")
    val rooms = (0 until entries.length()).map { index ->
      val item = entries.getJSONObject(index)
      val id = item.getString("id")
      val capacity = item.getInt("capacity")
      val players = item.getInt("players")
      if (!idPattern.matches(id) || capacity !in 2..4 || players !in 1..capacity) throw RoomFailure("invalid_room")
      CatalogRoom(id, item.getString("name"), item.getString("ownerName"), players, capacity,
        item.getString("language"), item.getString("voice"), item.optJSONObject("profile")?.let { RoomProfile.read(it) },
        item.optionalText("description"), item.optionalText("joinUnavailableReason"),
        item.optionalText("region"), item.optionalText("discord"), item.optBoolean("requiresPassword"))
    }
    return CatalogPage(rooms, response.optBoolean("more"))
  }

  fun createPublic(build: JSONObject, language: String, voiceExpected: Boolean,
    details: RoomCreation): OnlineRoom =
    authorized("POST", "/v1/rooms/public", roomDetails(build, details)
      .put("language", language).put("voiceExpected", voiceExpected)).room()!!

  fun joinPublic(id: String, build: JSONObject, password: String? = null): OnlineRoom =
    roomAction(id, "join", JSONObject(build.toString()).put("password", password)).room()!!
  fun unlist(id: String): OnlineRoom = roomAction(id, "unlist").room()!!
  fun setReady(id: String, ready: Boolean): OnlineRoom =
    roomAction(id, "ready", JSONObject().put("ready", ready)).room()!!

  fun editRoom(id: String, name: String, listed: Boolean?, capacity: Int?, description: String? = null): OnlineRoom {
    val data = JSONObject().put("name", name.ifBlank { null } ?: JSONObject.NULL)
    if (listed != null) data.put("listed", listed)
    if (capacity != null) data.put("capacity", capacity)
    if (description != null) data.put("description", description.trim().takeIf(String::isNotBlank) ?: JSONObject.NULL)
    return roomAction(id, "settings", data).room()!!
  }

  val friendsEnrolled get() = prefs.getBoolean("friendsEnrolled", false)

  fun enrollFriends(): FriendsState = synchronized(registration) {
    val key = friendsDeviceKey()
    val result = friendAction("enroll", JSONObject().put("deviceKey", key)).friendsState()
    if (!prefs.edit().putBoolean("friendsEnrolled", true).commit()) throw IOException("friends storage")
    result
  }

  private fun friendsDeviceKey(): String = prefs.getString("friendsDeviceKey", null) ?: Base64.encodeToString(
    ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
  ).also {
    if (!prefs.edit().putString("friendsDeviceKey", it).commit()) throw IOException("friends storage")
  }

  fun createRecoveryKey(): String = friendAction("recovery-key", JSONObject()).getString("recoveryKey")

  fun restoreFriends(recoveryKey: String) = synchronized(registration) {
    val key = recoveryKey.trim()
    if (!RoomInviteLinks.validToken(key)) throw RoomFailure("friends_recovery_invalid")
    val existingRoom = try {
      current()
    } catch (failure: RoomFailure) {
      if (failure.code != "session_expired") throw failure
      null
    }
    if (friendsEnrolled || existingRoom != null) throw RoomFailure("friends_device_exists")
    val device = friendsDeviceKey()
    val result = try {
      request("POST", "/v1/friends/restore", JSONObject().put("recoveryKey", key).put("deviceKey", device), null)
    } catch (failure: RoomFailure) {
      if (failure.code != "friends_recovery_invalid") throw failure
      // Retry using the device key when the server consumed the recovery key before a response reached us.
      try {
        request("POST", "/v1/friends/renew", JSONObject().put("deviceKey", device), null)
      } catch (renewError: RoomFailure) {
        if (renewError.code == "friends_device_unknown") throw failure
        throw renewError
      }
    }
    val token = result.getString("token")
    if (!RoomInviteLinks.validToken(token) ||
      !prefs.edit().putString("token", token).putBoolean("friendsEnrolled", true).remove("room").commit()) {
      throw IOException("friends storage")
    }
  }

  fun friendsState(showPresence: Boolean? = null): FriendsState =
    friendAction("state", JSONObject().put("showPresence", showPresence)).friendsState()

  fun requestFriend(code: String): FriendsState =
    friendAction("request", JSONObject().put("code", code)).friendsState()

  fun setFriend(player: String, accept: Boolean): FriendsState =
    friendAction(if (accept) "accept" else "remove", JSONObject().put("playerId", player)).friendsState()

  fun inviteFriend(player: String, room: String) {
    friendAction("invite", JSONObject().put("playerId", player).put("roomId", room))
  }

  fun dismissFriendInvite(invite: String): FriendsState =
    friendAction("dismiss", JSONObject().put("inviteId", invite)).friendsState()

  fun joinFriendInvite(invite: String, build: JSONObject, password: String?): OnlineRoom =
    friendAction("join", JSONObject(build.toString()).put("inviteId", invite).put("password", password)).room()!!

  private fun friendAction(action: String, data: JSONObject): JSONObject = authorized("POST", "/v1/friends/$action", data)

  fun nickname(): String = authorized("GET", "/v1/players/self").getJSONObject("player").getString("name")

  fun renamePlayer(name: String): OnlineRoom? =
    existing("POST", "/v1/players/self", JSONObject().put("name", name)).room()

  fun preview(invite: JSONObject): RoomInvite {
    val response = authorized("POST", "/v1/invites/preview", invite)
    val profile = RoomProfile.read(response.getJSONObject("profile"))
    return RoomInvite(response.getString("ownerName"), profile.title, profile, response.optBoolean("requiresPassword"))
  }
  fun join(invite: JSONObject, build: JSONObject, password: String? = null): OnlineRoom {
    val request = JSONObject(build.toString()).put("password", password)
    invite.keys().forEach { request.put(it, invite.getString(it)) }
    return authorized("POST", "/v1/invites/join", request).room()!!
  }
  override fun heartbeat(id: String): OnlineRoom = roomAction(id, "heartbeat").room()!!
  fun leave(id: String) { roomAction(id, "leave") }
  fun rotate(id: String): OnlineRoom = roomAction(id, "invite").room()!!
  fun revokeInvite(id: String): OnlineRoom = existing("DELETE", "/v1/rooms/$id/invite").room()!!

  fun kick(room: String, target: RoomPlayer): OnlineRoom =
    roomAction(room, "kick", JSONObject().put("playerId", target.id)).room()!!

  fun block(room: String, target: RoomPlayer): OnlineRoom? =
    roomAction(room, "block", JSONObject().put("playerId", target.id)).room()

  fun blockedPlayers(): List<RoomPlayer> {
    if (prefs.getString("token", null) == null) return emptyList()
    return existing("GET", "/v1/players/blocks").getJSONArray("players").players()
  }

  fun unblock(target: RoomPlayer) {
    existing("DELETE", "/v1/players/blocks/${target.id}")
  }
  fun prepare(room: OnlineRoom, build: JSONObject, runId: String, newLaunch: Boolean = false): JSONObject =
    roomAction(room.id, "transport/prepare", JSONObject(build.toString())
      .put("generation", room.generation).put("runId", runId).put("newLaunch", newLaunch))
  fun restart(id: String, generation: Long): Long =
    roomAction(id, "transport/restart", JSONObject().put("generation", generation)).getLong("generation")
  fun send(id: String, generation: Long, sdp: String, peer: String?) {
    roomAction(id, signalingPath(peer), JSONObject().put("generation", generation).put("sdp", sdp))
  }
  fun voiceToken(id: String): RoomVoiceTicket {
    val answer = roomAction(id, "voice/token")
    val url = answer.getString("url")
    val endpoint = URI(url)
    val secure = endpoint.scheme == "wss" ||
      (endpoint.scheme == "ws" && endpoint.host in setOf("127.0.0.1", "localhost") && origin.startsWith("http://127.0.0.1:"))
    if (!secure || endpoint.host.isNullOrBlank() || endpoint.userInfo != null || endpoint.fragment != null ||
      endpoint.query != null || endpoint.path !in setOf("", "/")) throw RoomFailure("invalid_voice_endpoint")
    return RoomVoiceTicket(url, answer.getString("token"))
  }

  fun receive(id: String, generation: Long, peer: String?): String? =
    existing("GET", "/v1/rooms/$id/${signalingPath(peer)}?generation=$generation").let { response ->
      if (response.isNull("sdp")) null else response.getString("sdp")
    }

  private fun signalingPath(peer: String?) = if (peer == null) "transport/sdp" else "transport/peers/$peer/sdp"

  private fun roomAction(room: String, action: String, data: JSONObject = JSONObject()) =
    existing("POST", "/v1/rooms/$room/$action", data)

  private fun existing(method: String, path: String, data: JSONObject? = null): JSONObject =
    request(method, path, data, prefs.getString("token", null) ?: throw RoomFailure("session_expired"))

  private fun authorized(method: String, path: String, data: JSONObject? = null): JSONObject {
    val session = synchronized(registration) {
      prefs.getString("token", null) ?: renewOrRegister()
    }
    return try {
      request(method, path, data, session)
    } catch (error: RoomFailure) {
      if (error.code != "session_expired") throw error
      val renewed = synchronized(registration) {
        prefs.getString("token", null)?.takeUnless { it == session } ?: renewOrRegister()
      }
      request(method, path, data, renewed)
    }
  }

  private fun renewOrRegister(): String {
    val response = if (friendsEnrolled) {
      val key = prefs.getString("friendsDeviceKey", null) ?: throw RoomFailure("friends_device_unknown")
      request("POST", "/v1/friends/renew", JSONObject().put("deviceKey", key), null)
    } else request("POST", "/v1/players", JSONObject(), null)
    val token = response.getString("token")
    if (!RoomInviteLinks.validToken(token) || !prefs.edit().putString("token", token).commit()) throw IOException("session storage")
    return token
  }

  private fun request(method: String, path: String, data: JSONObject?, token: String?): JSONObject {
    if (!isEnabled) throw RoomFailure("online_disabled")
    val connection = URL(origin + path).openConnection() as HttpURLConnection
    try {
      connection.requestMethod = method
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 5_000
      connection.readTimeout = 7_000
      connection.setRequestProperty("Accept", "application/json")
      if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
      if (data != null) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
      }
      val status = connection.responseCode
      if (status == 204) return JSONObject()
      val success = status in 200..299
      val stream = if (success) connection.inputStream else connection.errorStream
      val response = stream?.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
          val size = it.read(buffer)
          if (size < 0) break
          if (output.size() + size > 131_072) throw IOException("room response too large")
          output.write(buffer, 0, size)
        }
        runCatching { JSONObject(output.toString("UTF-8")) }.getOrNull()
      }
      if (!success || response == null) throw RoomFailure(response?.optString("error")?.takeIf(String::isNotBlank) ?: "unavailable")
      return response
    } finally {
      connection.disconnect()
    }
  }

  private fun JSONObject.room(): OnlineRoom? {
    val value = optJSONObject("room") ?: return null
    val profile = RoomProfile.read(value.getJSONObject("profile"))
    val id = value.getString("id")
    if (!idPattern.matches(id)) throw RoomFailure("invalid_room")
    val remaining = value.getLong("membershipExpiresAt") - value.getLong("serverTime")
    val ready = value.optJSONArray("readyPlayers")
    return OnlineRoom(id, value.getString("ownerId"), value.getJSONArray("members").players(), value.getLong("generation"),
      remaining.coerceIn(0, 600), value.optJSONObject("invite")?.let { RoomLink(it.getString("code"), it.getString("url")) },
      value.optBoolean("voiceAvailable"), value.optString("visibility") == "public", value.optBoolean("isOwner"),
      value.optString("selfId").takeIf(idPattern::matches), profile.title, value.getJSONObject("profile").getInt("capacity"),
      value.optString("customName").takeUnless { value.isNull("customName") || it.isBlank() },
      ready?.let { entries -> (0 until entries.length()).map(entries::getString).toSet() }, profile,
      value.optionalText("description"), value.optionalText("region"), value.optionalText("discord"))
  }

  private fun JSONObject.optionalText(key: String) = if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

  private fun JSONArray.players(): List<RoomPlayer> = (0 until length()).map { index ->
    val player = getJSONObject(index)
    val id = player.getString("id")
    if (!idPattern.matches(id)) throw RoomFailure("invalid_player")
    RoomPlayer(id, player.getString("name"))
  }

  companion object {
    const val PROFILE = "halo2-usa-europe-base"
    val origin = BuildConfig.ONLINE_ORIGIN
    internal val idPattern = Regex("[a-f0-9]{32}")
    private val codePattern = Regex("[0-9A-HJKMNP-TV-Z]{4}-?[0-9A-HJKMNP-TV-Z]{4}", RegexOption.IGNORE_CASE)
    private val registration = Any()

    fun code(value: String): JSONObject = value.trim().takeIf(codePattern::matches)?.let { JSONObject().put("code", it) }
      ?: throw RoomFailure("invalid_invite")

    fun token(value: String): JSONObject = value.takeIf(RoomInviteLinks::validToken)?.let { JSONObject().put("token", it) }
      ?: throw RoomFailure("invalid_invite")

    fun build(id: String, revision: Long, digest: String, mods: List<String>,
      profile: RoomProfile = RoomProfile.halo2, titleUpdate: Long? = null) = JSONObject()
      .put("profileId", profile.id).put("profileRevision", profile.revision)
      .put("build", JSONObject().put("titleId", id).put("xbeRevision", revision)
        .put("xbeSha256", digest).put("titleUpdate", titleUpdate ?: JSONObject.NULL).put("mods", JSONArray(mods)))
  }
}
