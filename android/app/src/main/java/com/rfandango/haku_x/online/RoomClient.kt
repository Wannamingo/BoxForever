package com.rfandango.haku_x.online

import android.content.Context
import com.rfandango.haku_x.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

internal class RoomFailure(val code: String) : IOException(code)

internal data class RoomInvite(val owner: String, val title: String)
internal data class RoomLink(val code: String, val url: String)
internal data class PrivateRoom(
  val id: String, val ownerId: String, val names: List<String>, val generation: Long,
  val leaseSeconds: Long, val link: RoomLink?,
)

internal class RoomClient(context: Context) {
  private val prefs = context.getSharedPreferences("online_private_rooms", Context.MODE_PRIVATE)
  val isEnabled get() = origin.isNotEmpty()

  fun current(): PrivateRoom? = authorized("GET", "/v1/rooms/current").room()
  fun create(build: JSONObject): PrivateRoom = authorized("POST", "/v1/rooms", build).room()!!
  fun preview(invite: JSONObject): RoomInvite {
    val response = authorized("POST", "/v1/invites/preview", invite)
    if (response.getJSONObject("profile").getString("id") != PROFILE) throw RoomFailure("unsupported_profile")
    return RoomInvite(response.getString("ownerName"), response.getJSONObject("profile").getString("title"))
  }
  fun join(invite: JSONObject, build: JSONObject): PrivateRoom {
    invite.keys().forEach { build.put(it, invite.getString(it)) }
    return authorized("POST", "/v1/invites/join", build).room()!!
  }
  fun heartbeat(id: String): PrivateRoom = roomAction(id, "heartbeat").room()!!
  fun leave(id: String) { roomAction(id, "leave") }
  fun rotate(id: String): PrivateRoom = roomAction(id, "invite").room()!!
  fun prepare(room: PrivateRoom, build: JSONObject): JSONObject =
    roomAction(room.id, "transport/prepare", build.put("generation", room.generation))
  fun restart(id: String, generation: Long): Long =
    roomAction(id, "transport/restart", JSONObject().put("generation", generation)).getLong("generation")
  fun send(id: String, generation: Long, sdp: String) {
    roomAction(id, "transport/sdp", JSONObject().put("generation", generation).put("sdp", sdp))
  }
  fun receive(id: String, generation: Long): String? =
    authorized("GET", "/v1/rooms/$id/transport/sdp?generation=$generation").let { response ->
      if (response.isNull("sdp")) null else response.getString("sdp")
    }

  private fun roomAction(room: String, action: String, data: JSONObject = JSONObject()) =
    authorized("POST", "/v1/rooms/$room/$action", data)

  private fun authorized(method: String, path: String, data: JSONObject? = null): JSONObject {
    val session = synchronized(registration) {
      prefs.getString("token", null) ?: register()
    }
    return try {
      request(method, path, data, session)
    } catch (error: RoomFailure) {
      if (error.code != "session_expired") throw error
      val renewed = synchronized(registration) {
        prefs.getString("token", null)?.takeUnless { it == session } ?: register()
      }
      request(method, path, data, renewed)
    }
  }

  private fun register(): String {
    val token = request("POST", "/v1/players", JSONObject(), null).getString("token")
    if (!tokenPattern.matches(token) || !prefs.edit().putString("token", token).commit()) throw IOException("session storage")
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

  private fun JSONObject.room(): PrivateRoom? {
    val value = optJSONObject("room") ?: return null
    if (value.getJSONObject("profile").getString("id") != PROFILE) throw RoomFailure("unsupported_profile")
    val id = value.getString("id")
    if (!idPattern.matches(id)) throw RoomFailure("invalid_room")
    val members = value.getJSONArray("members")
    val names = (0 until members.length()).map { members.getJSONObject(it).getString("name") }
    val remaining = value.getLong("membershipExpiresAt") - value.getLong("serverTime")
    return PrivateRoom(id, value.getString("ownerId"), names, value.getLong("generation"),
      remaining.coerceIn(0, 600), value.optJSONObject("invite")?.let { RoomLink(it.getString("code"), it.getString("url")) })
  }

  companion object {
    const val PROFILE = "halo2-usa-europe-base"
    val origin = BuildConfig.ONLINE_ORIGIN
    internal val idPattern = Regex("[a-f0-9]{32}")
    private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
    private val codePattern = Regex("[0-9A-HJKMNP-TV-Z]{4}-?[0-9A-HJKMNP-TV-Z]{4}", RegexOption.IGNORE_CASE)
    private val registration = Any()

    fun code(value: String): JSONObject = value.trim().takeIf(codePattern::matches)?.let { JSONObject().put("code", it) }
      ?: throw RoomFailure("invalid_invite")

    fun token(value: String): JSONObject = value.takeIf(tokenPattern::matches)?.let { JSONObject().put("token", it) }
      ?: throw RoomFailure("invalid_invite")

    fun inviteToken(link: String): String? {
      if (origin.isEmpty()) return null
      val uri = runCatching { URI(link) }.getOrNull() ?: return null
      val expected = URI(origin)
      if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return null
      val candidate = when {
        uri.scheme == expected.scheme && uri.host == expected.host && uri.port == expected.port &&
          uri.rawPath?.startsWith("/online/invite/") == true -> uri.rawPath.removePrefix("/online/invite/")
        expected.scheme == "http" && expected.host == "127.0.0.1" &&
          uri.scheme == "boxforever-online-qa" && uri.host == "invite" && uri.port == -1 -> uri.rawPath?.removePrefix("/")
        else -> null
      }
      return candidate?.takeIf(tokenPattern::matches)
    }

    fun build(id: String, revision: Long, digest: String, mods: List<String>) = JSONObject()
      .put("profileId", PROFILE).put("profileRevision", 1)
      .put("build", JSONObject().put("titleId", id).put("xbeRevision", revision)
        .put("xbeSha256", digest).put("titleUpdate", JSONObject.NULL).put("mods", JSONArray(mods)))
  }
}
