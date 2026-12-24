package com.rfandango.haku_x.online

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.ModCatalog
import com.rfandango.haku_x.data.ModChoices
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.data.hdd.HddStore
import com.rfandango.haku_x.data.hdd.XboxHdd
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal data class RoomRunLink(val peer: String?, val directory: File)

internal class RoomRun private constructor(val directory: File) {
  val id: String get() = directory.name
  val roomId: String get() = metadata.getString("room")
  val build: JSONObject get() = JSONObject(metadata.getString("build"))
  val generation: Long get() = metadata.getLong("generation")
  val recommendHosting: Boolean get() = metadata.optBoolean("recommendHosting")
  val xboxLive: Boolean get() = metadata.optBoolean("xboxLive")
  val halo2: Boolean get() = build.optString("profileId") == RoomClient.PROFILE
  val participants: Set<String> get() = metadata.optJSONArray("participants").ids().toSet()
  val links: List<RoomRunLink> get() = linkDirectories(metadata.optJSONArray("peers").ids())
  private val metadata get() = JSONObject(File(directory, "control.json").readText())

  fun configure(data: JSONObject, expectedLinks: List<RoomRunLink>? = null): List<RoomRunLink> {
    if (data.getString("backend") != "libdatachannel" ||
      data.getString("icePolicy") != "auto") throw RoomFailure("invalid_transport")
    val peers = data.optJSONArray("peers")
    val roles = if (peers == null) {
      listOf(data.getString("role"))
    } else {
      (0 until peers.length()).map { peers.getJSONObject(it).getString("role") }
    }
    val ids = if (peers == null) emptyList() else {
      (0 until peers.length()).map { peers.getJSONObject(it).getString("id") }.also { values ->
        if (values.size !in 2..3 || values.toSet().size != values.size || values.any { !RoomClient.idPattern.matches(it) }) {
          throw RoomFailure("invalid_transport")
        }
      }
    }
    if (roles.any { it !in setOf("offer", "answer") }) throw RoomFailure("invalid_transport")
    val links = linkDirectories(ids)
    if (expectedLinks != null && links != expectedLinks) throw RoomFailure("transport_replaced")
    val servers = data.getJSONArray("iceServers")
    val entries = (0 until servers.length()).map(servers::getJSONObject)
    val stun = entries.single { it.getJSONArray("urls").getString(0).startsWith("stun:") }
      .getJSONArray("urls").getString(0)
    val turn = entries.single { it.getJSONArray("urls").getString(0).startsWith("turn:") }
    val uri = turn.getJSONArray("urls").getString(0)
    if (!Regex("turn:[A-Za-z0-9.-]+:[0-9]{1,5}\\?transport=udp").matches(uri) ||
      !Regex("stun:[A-Za-z0-9.-]+:[0-9]{1,5}").matches(stun)) throw RoomFailure("invalid_transport")
    val user = URLEncoder.encode(turn.getString("username"), "UTF-8")
    val secret = URLEncoder.encode(turn.getString("credential"), "UTF-8")
    write("ice-server", "turn:$user:$secret@${uri.removePrefix("turn:")}")
    write("stun-server", stun)
    write("policy", "auto")
    links.zip(roles).forEach { (link, role) ->
      if (!link.directory.isDirectory && !link.directory.mkdir()) throw IOException("room link storage")
      write(link.directory, "role", role)
    }
    if (ids.isNotEmpty()) write("link-count", ids.size.toString())
    return links
  }

  private fun linkDirectories(ids: List<String>): List<RoomRunLink> =
    if (ids.isEmpty()) listOf(RoomRunLink(null, directory))
    else ids.mapIndexed { index, peer -> RoomRunLink(peer, File(directory, "peer-$index")) }

  private fun JSONArray?.ids(): List<String> = if (this == null) emptyList() else
    (0 until length()).map(::getString)

  fun lease(deadline: Long) = write("lease", deadline.toString())
  fun revoke() = write("lease", "0")

  fun write(name: String, data: String) = write(directory, name, data)

  fun write(target: File, name: String, data: String) {
    val temporary = File.createTempFile("atomic-", ".tmp", target)
    try {
      temporary.writeText(data, Charsets.UTF_8)
      Files.move(temporary.toPath(), File(target, name).toPath(), StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING)
    } finally {
      temporary.delete()
    }
  }

  fun done() = directory.deleteRecursively()

  companion object {
    const val EXTRA = "online_room_run"

    private fun root(context: Context) = File(context.noBackupFilesDir, "online-m1")

    fun open(context: Context, id: String?): RoomRun? = id?.takeIf(RoomClient.idPattern::matches)?.let {
      File(root(context), it).takeIf { path -> File(path, "control.json").isFile }?.let(::RoomRun)
    }

    fun hasRunningGame(context: Context): Boolean =
      context.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.any {
        it.processName == context.packageName + ":native"
      } == true

    fun probe(context: Context, game: Game, profile: RoomProfile = RoomProfile.halo2): JSONObject {
      if (NetworkFolders.isNetwork(game.uri)) throw RoomFailure("local_disc_required")
      val titleId = "%08X".format(profile.titleId)
      val media = XboxDisc.open(context, game.uri) { disc ->
        if (disc.titleId != profile.titleId || !profile.matchLocalDisc && disc.version != profile.xbeRevision) return@open null
        val xbe = disc.file(listOf("default.xbe"), 16 * 1024 * 1024) ?: return@open null
        Triple(disc.version, disc.regions, MessageDigest.getInstance("SHA-256").digest(xbe).joinToString("") { "%02x".format(it) })
      } ?: throw RoomFailure("incompatible_edition")
      val (revision, regions, digest) = media
      if (!profile.matchLocalDisc && digest != profile.xbeSha256) throw RoomFailure("incompatible_edition")
      val e = XboxHdd.folder(HddStore(context).root, 1)
      fun child(parent: File, name: String) = parent.listFiles()?.firstOrNull { it.name.equals(name, true) }
      val update = child(e, "TDATA")?.let { child(it, titleId) }?.let { child(it, "\$u") }
        ?.let { child(it, "default.xbe") }?.takeIf(File::isFile)
      val titleUpdate = update?.let { file ->
        XboxDisc.open(context, Uri.fromFile(file)) { disc -> disc.version.takeIf { disc.titleId == profile.titleId } }
          ?: throw RoomFailure("incompatible_title_update")
      }
      if (!profile.matchLocalDisc && titleUpdate != profile.titleUpdate) throw RoomFailure("incompatible_title_update")
      val key = GameOverrides.gameKey(profile.titleId, revision, game.relativePath)
      val mods = ModCatalog.load(context, key, regions)
      val choices = ModChoices(context, key).snapshot()
      val active = mods.mods.filter { choices.mod(it.id) }.map { it.id } +
        mods.cheats.filter { choices.cheat(it.name) }.map { "cheat" }
      if (active.isNotEmpty()) throw RoomFailure("incompatible_mods")
      return RoomClient.build(titleId, revision, digest, emptyList(), profile, titleUpdate)
    }

    suspend fun stage(context: Context, build: JSONObject, membership: RoomMembership, roomId: String): RoomRun {
      if (hasRunningGame(context)) throw RoomFailure("game_running")
      val client = RoomClient(context)
      val runId = UUID.randomUUID().toString().replace("-", "")
      var status = membership.requireRoom(roomId, renew = true)
      val xboxLive = checkNotNull(status.room).profile.xboxLive
      if (xboxLive && AppPrefs(context).networkMode != AppPrefs.NET_INSIGNIA) {
        throw RoomFailure("insignia_required")
      }
      val transport = if (xboxLive) null else try {
        client.prepare(checkNotNull(status.room), build, runId, newLaunch = true)
      } catch (error: RoomFailure) {
        if (error.code != "stale_generation") throw error
        status = membership.requireRoom(roomId)
        client.prepare(checkNotNull(status.room), build, runId, newLaunch = true)
      }
      val root = root(context)
      val cutoff = System.currentTimeMillis() - 86_400_000
      root.listFiles()?.filter { RoomClient.idPattern.matches(it.name) && it.lastModified() < cutoff }
        ?.forEach(File::deleteRecursively)
      val dir = File(root, runId)
      if (!dir.mkdirs()) throw IOException("room run storage")
      val run = RoomRun(dir)
      try {
        val links = transport?.let { run.configure(it) }.orEmpty()
        val members = checkNotNull(status.room).members.map { it.id }
        val peerIds = links.mapNotNull { it.peer }
        if (peerIds.isNotEmpty() && (peerIds + status.room?.selfId).toSet() != members.toSet()) {
          throw RoomFailure("transport_replaced")
        }
        run.lease(status.leaseDeadline)
        run.write("control.json", JSONObject().put("room", roomId)
          .put("generation", transport?.getLong("generation") ?: checkNotNull(status.room).generation)
          .put("xboxLive", xboxLive)
          .put("build", build.toString()).put("recommendHosting", status.room?.isOwner == true)
          .put("peers", JSONArray(peerIds)).put("participants", JSONArray(members)).toString())
        return run
      } catch (e: Exception) {
        run.done()
        throw e
      }
    }
  }
}
