package com.rfandango.haku_x.online

import android.app.ActivityManager
import android.content.Context
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.ModCatalog
import com.rfandango.haku_x.data.ModChoices
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.data.hdd.HddStore
import com.rfandango.haku_x.data.hdd.XboxHdd
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal class RoomRun private constructor(val directory: File) {
  val id: String get() = directory.name
  val roomId: String get() = metadata.getString("room")
  val build: JSONObject get() = JSONObject(metadata.getString("build"))
  val generation: Long get() = metadata.getLong("generation")
  private val metadata get() = JSONObject(File(directory, "control.json").readText())

  fun configure(data: JSONObject) {
    val role = data.getString("role")
    if (role !in setOf("offer", "answer") || data.getString("backend") != "libdatachannel" ||
      data.getString("icePolicy") != "auto") throw RoomFailure("invalid_transport")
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
    write("role", role)
    write("policy", "auto")
  }

  fun lease(deadline: Long) = write("lease", deadline.toString())
  fun revoke() = write("lease", "0")

  fun write(name: String, data: String) {
    val temporary = File.createTempFile("atomic-", ".tmp", directory)
    try {
      temporary.writeText(data, Charsets.UTF_8)
      Files.move(temporary.toPath(), File(directory, name).toPath(), StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING)
    } finally {
      temporary.delete()
    }
  }

  fun done() = directory.deleteRecursively()

  companion object {
    const val EXTRA = "online_room_run"
    const val HALO_ID = 0x4D530064L
    private const val HALO_XBE = "03215919bb7163259257d361f4c7bf802a7ab12aa85e2689436369b5c427935d"

    private fun root(context: Context) = File(context.noBackupFilesDir, "online-m1")

    fun open(context: Context, id: String?): RoomRun? = id?.takeIf(RoomClient.idPattern::matches)?.let {
      File(root(context), it).takeIf { path -> File(path, "control.json").isFile }?.let(::RoomRun)
    }

    fun hasRunningGame(context: Context): Boolean =
      context.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.any {
        it.processName == context.packageName + ":native"
      } == true

    fun probe(context: Context, game: Game): JSONObject {
      if (NetworkFolders.isNetwork(game.uri)) throw RoomFailure("local_disc_required")
      val media = XboxDisc.open(context, game.uri) { disc ->
        if (disc.titleId != HALO_ID || disc.version != 3L) return@open null
        val xbe = disc.file(listOf("default.xbe"), 16 * 1024 * 1024) ?: return@open null
        MessageDigest.getInstance("SHA-256").digest(xbe).joinToString("") { "%02x".format(it) }
      } ?: throw RoomFailure("incompatible_edition")
      if (media != HALO_XBE) throw RoomFailure("incompatible_edition")
      val e = XboxHdd.folder(HddStore(context).root, 1)
      fun child(parent: File, name: String) = parent.listFiles()?.firstOrNull { it.name.equals(name, true) }
      val update = child(e, "TDATA")?.let { child(it, "4D530064") }?.let { child(it, "\$u") }
      if (update?.let { child(it, "default.xbe") }?.isFile == true) throw RoomFailure("incompatible_title_update")
      val key = GameOverrides.gameKey(HALO_ID, 3L, game.relativePath)
      val mods = ModCatalog.load(context, key)
      val choices = ModChoices(context, key).snapshot()
      val active = mods.mods.filter { choices.mod(it.id) }.map { it.id } +
        mods.cheats.filter { choices.cheat(it.name) }.map { "cheat" }
      return RoomClient.build("4D530064", 3, media, active)
    }

    suspend fun stage(context: Context, build: JSONObject, membership: RoomMembership, roomId: String): RoomRun {
      if (hasRunningGame(context)) throw RoomFailure("game_running")
      val client = RoomClient(context)
      var status = membership.requireRoom(roomId, renew = true)
      var room = checkNotNull(status.room)
      val prefs = context.getSharedPreferences("online_private_rooms", Context.MODE_PRIVATE)
      if (prefs.getLong("generation:${room.id}", -1) == room.generation) {
        try {
          client.restart(room.id, room.generation)
        } catch (error: RoomFailure) {
          if (error.code != "stale_generation") throw error
        }
        status = membership.requireRoom(roomId)
        room = checkNotNull(status.room)
      }
      val transport = client.prepare(room, build)
      val root = root(context)
      val cutoff = System.currentTimeMillis() - 86_400_000
      root.listFiles()?.filter { RoomClient.idPattern.matches(it.name) && it.lastModified() < cutoff }
        ?.forEach(File::deleteRecursively)
      val dir = File(root, UUID.randomUUID().toString().replace("-", ""))
      if (!dir.mkdirs()) throw IOException("room run storage")
      val run = RoomRun(dir)
      try {
        run.configure(transport)
        run.lease(status.leaseDeadline)
        run.write("control.json", JSONObject().put("room", room.id).put("generation", room.generation)
          .put("build", build.toString()).toString())
        if (!prefs.edit().putLong("generation:${room.id}", room.generation).commit()) throw IOException("room run storage")
        return run
      } catch (e: Exception) {
        run.done()
        throw e
      }
    }
  }
}
