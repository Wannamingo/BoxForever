package com.rfandango.haku_x.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.rfandango.haku_x.data.hdd.UserDataArchive
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Opt-in sync for one title's in-game progress, using the existing cloud account and folder. */
internal object CloudGameData {
  private val archiveName = Regex("BF-UDATA-([0-9A-F]{8})-([0-9a-f]{64})-(0|[0-9a-f]{64})-(\\d{1,16})-[0-9a-f]{32}\\.zip")
  private val choiceName = Regex("BF-UDATA-choice-([0-9A-F]{8})-([0-9a-f]{64})-[0-9a-f]{32}\\.zip")
  private val sha = Regex("[0-9a-f]{64}")
  private val states = MutableStateFlow<Map<String, Status>>(emptyMap())
  val status = states.asStateFlow()

  enum class Phase { PENDING, CURRENT, CONFLICT, SIGN_IN }
  data class Status(val phase: Phase, val choices: List<Version> = emptyList(),
    val local: String? = null, val heads: Set<String> = emptySet(), val connection: String? = null)
  data class Version(val name: String, val state: String, val parent: String, val time: Long, val device: String? = null) {
    val id get() = CloudSlotHistory.id((state + ':' + parent).toByteArray(Charsets.UTF_8))
  }
  private data class History(val versions: List<Version>, val graph: CloudSlotHistory.Graph)
  private class Deferred : IOException("UDATA will sync when the game and other save operations finish")

  private fun root(context: Context) = File(context.filesDir, "cloud-udata")
  private fun enabledDir(context: Context) = File(root(context), "enabled")
  private fun selected(context: Context, id: String) = File(enabledDir(context), id)

  fun ids(context: Context): List<String> = enabledDir(context).list()?.filter(UserDataArchive.titleId::matches).orEmpty().sorted()
  fun enabled(context: Context, id: String) = UserDataArchive.titleId.matches(id) && selected(context, id).isFile

  fun setEnabled(context: Context, id: String, enabled: Boolean) {
    require(UserDataArchive.titleId.matches(id))
    val file = selected(context, id)
    if (enabled) {
      file.parentFile?.mkdirs()
      check(file.isFile || file.createNewFile())
      update(id, Status(Phase.PENDING))
      CloudGameDataJob.schedule(context)
    } else {
      check(!file.exists() || file.delete())
      states.update { it - id }
    }
  }

  fun beforeLaunch(context: Context, id: String) {
    if (!enabled(context, id) || !CloudSaves.isConnected(context)) return
    val deadline = android.os.SystemClock.elapsedRealtime() + 2500
    val future = FutureTask { sync(context, id) { android.os.SystemClock.elapsedRealtime() < deadline } }
    Thread(future, "UDATA before launch").start()
    runCatching { future.get(2500, TimeUnit.MILLISECONDS) }
  }

  fun sync(context: Context, id: String, running: () -> Boolean = { true }): Boolean = execute(context, id) {
    CloudSaves.withConnectedFolder(context) { folder, connection, current ->
      val valid = { current() && enabled(context, id) && running() }
      if (!valid()) throw Deferred()
      val record = checkpoint(context, id, connection)
      val base = readBase(record)
      val local = inspect(context, id)
      val history = history(folder, id)
      val graph = history.graph
      val latest = graph.latest
      val baseState = graph.baseState(base)
      val next = when {
        latest == null && graph.hasHistory -> CloudSlotHistory.Sync.CONFLICT
        local == null && base.isNotEmpty() -> CloudSlotHistory.Sync.IDLE
        local != null && local == latest?.state -> CloudSlotHistory.Sync.ACKNOWLEDGE
        latest != null && (local == null || local == baseState) -> CloudSlotHistory.Sync.DOWNLOAD
        local == null -> CloudSlotHistory.Sync.IDLE
        latest == null || latest.id == base || latest.state == baseState -> CloudSlotHistory.Sync.UPLOAD
        else -> CloudSlotHistory.Sync.CONFLICT
      }
      when (next) {
        CloudSlotHistory.Sync.IDLE -> Status(Phase.CURRENT)
        CloudSlotHistory.Sync.ACKNOWLEDGE -> {
          acknowledge(record, checkNotNull(latest).id, valid)
          Status(Phase.CURRENT)
        }
        CloudSlotHistory.Sync.UPLOAD -> {
          val parent = if (latest != null && graph.heads.size > 1)
            resolve(context, folder, id, latest.state, graph.headIds(), valid) else latest?.id ?: "0"
          val published = publish(context, folder, id, checkNotNull(local), parent, valid)
          acknowledge(record, published.id, valid)
          Status(Phase.CURRENT)
        }
        CloudSlotHistory.Sync.DOWNLOAD -> {
          val node = checkNotNull(latest)
          val version = history.versions.first { it.state == node.state }
          install(context, folder, id, version, local, valid)
          acknowledge(record, node.id, valid)
          Status(Phase.CURRENT)
        }
        CloudSlotHistory.Sync.CONFLICT -> {
          // Publish independent local progress as another branch, without moving either device's saves.
          val copies = if (local != null && graph.heads.none { it.state == local }) {
            val parent = base.takeIf { sha.matches(it) && graph.hasNode(it) } ?: "0"
            history.versions + publish(context, folder, id, local, parent, valid)
          } else history.versions
          val branched = if (copies === history.versions) graph else {
            val added = copies.last()
            graph.withVersion(CloudSlotHistory.Node(added.id, added.state, setOf(added.parent)))
          }
          val choices = branched.heads.mapNotNull { head -> copies.firstOrNull { it.state == head.state } }
            .distinctBy(Version::state).sortedByDescending(Version::time).map { version ->
              version.copy(device = runCatching { metadata(folder, version).optString("device").take(100) }.getOrNull())
            }
          Status(Phase.CONFLICT, choices, local, branched.headIds(), connection)
        }
      }
    } ?: throw Deferred()
  }

  /** A resolution records which copy to use and keeps every original archive recoverable. */
  fun choose(context: Context, id: String, choice: Version, shown: Status): Boolean = execute(context, id) {
    CloudSaves.withConnectedFolder(context) { folder, connection, current ->
      val valid = { current() && enabled(context, id) }
      if (!valid() || connection != shown.connection) throw Deferred()
      val local = inspect(context, id)
      val history = history(folder, id)
      val graph = history.graph
      val selected = history.versions.firstOrNull { it.name == choice.name && it.state == choice.state }
      if (graph.incomplete || graph.headIds() != shown.heads || local != shown.local || selected == null ||
        local != null && graph.heads.none { it.state == local }) throw Deferred()
      if (local != selected.state) install(context, folder, id, selected, local, valid)
      val resolved = resolve(context, folder, id, selected.state, graph.headIds(), valid)
      acknowledge(checkpoint(context, id, connection), resolved, valid)
      Status(Phase.CURRENT)
    } ?: throw Deferred()
  }

  private fun resolve(context: Context, folder: CloudSaveFolder, id: String, state: String, parents: Set<String>,
    valid: () -> Boolean): String {
    val resolution = CloudSlotHistory.encode("$id.0", state, parents)
    val resolved = CloudSlotHistory.id(resolution)
    val file = File.createTempFile("udata-choice-", ".zip", context.cacheDir)
    try {
      ZipOutputStream(file.outputStream()).use {
        it.putNextEntry(ZipEntry("choice.json"))
        it.write(resolution)
        it.closeEntry()
      }
      if (!valid()) throw Deferred()
      folder.publish("BF-UDATA-choice-$id-$resolved-${nonce()}", file, resolution)
      return resolved
    } finally { file.delete() }
  }

  private fun execute(context: Context, id: String, action: () -> Status): Boolean {
    if (!enabled(context, id) || !CloudSaves.isConnected(context)) return true
    return try {
      val result = action()
      if (enabled(context, id) && CloudSaves.isConnected(context)) update(id, result)
      true
    } catch (error: DriveSignInRequired) {
      update(id, Status(Phase.SIGN_IN))
      true
    } catch (error: Exception) {
      if (enabled(context, id)) update(id, Status(Phase.PENDING))
      if (error !is Deferred) Log.w("hakuX-cloud-udata", "Sync deferred for $id", error)
      false
    }
  }

  private fun update(id: String, status: Status) = states.update { it + (id to status) }

  private fun inspect(context: Context, id: String): String? =
    (UserDataArchive.withStoppedGuest(context) { Snapshot(UserDataArchive.version(it, id)) } ?: throw Deferred()).version

  private data class Snapshot(val version: String?)

  private fun history(folder: CloudSaveFolder, id: String): History {
    // Cloud providers index root files as well as the old per-slot directories.
    val names = folder.names("$id.0", SaveStateStore.CLOUD_SLOT)
    val versions = names.mapNotNull { filename ->
      val (title, state, parent, time) = archiveName.matchEntire(filename)?.destructured ?: return@mapNotNull null
      if (title != id || marker(filename) !in names) return@mapNotNull null
      Version(filename, state, parent, time.toLong())
    }.sortedBy(Version::name)
    val choices = names.mapNotNull { filename ->
      val (title, digest) = choiceName.matchEntire(filename)?.destructured ?: return@mapNotNull null
      if (title != id || marker(filename) !in names) return@mapNotNull null
      CloudSlotHistory.decode("$id.0", digest, folder.readSmall(marker(filename), CloudSlotHistory.recordLimit))
    }
    return History(versions, CloudSlotHistory.Graph(versions.map { CloudSlotHistory.Node(it.id, it.state, setOf(it.parent)) }, choices))
  }

  private fun marker(filename: String) = filename.removeSuffix(".zip") + ".ready.txt"
  private fun nonce() = UUID.randomUUID().toString().replace("-", "")
  private fun metadata(folder: CloudSaveFolder, version: Version) =
    JSONObject(folder.readSmall(marker(version.name), 1024).toString(Charsets.UTF_8)).also {
      require(it.getInt("format") == 1 && it.getString("state") == version.state && sha.matches(it.getString("sha256")))
    }

  private fun publish(context: Context, folder: CloudSaveFolder, id: String, state: String, parent: String,
    valid: () -> Boolean): Version {
    val archive = File.createTempFile("udata-publish-", ".zip", context.cacheDir)
    try {
      UserDataArchive.withStoppedGuest(context) { e ->
        if (!valid() || UserDataArchive.version(e, id) != state) throw Deferred()
        UserDataArchive.write(e, id, archive)
      } ?: throw Deferred()
      val checksum = SlotArchive.digest(archive)
      val time = Instant.now().toEpochMilli()
      val stem = "BF-UDATA-$id-$state-$parent-$time-${nonce()}"
      val device = CloudSaves.deviceName(context)
      val marker = JSONObject().put("format", 1).put("state", state).put("sha256", checksum)
        .put("bytes", archive.length()).put("device", device).toString().toByteArray(Charsets.UTF_8)
      if (!valid()) throw Deferred()
      folder.publish(stem, archive, marker)
      return Version("$stem.zip", state, parent, time, device)
    } finally { archive.delete() }
  }

  private fun install(context: Context, folder: CloudSaveFolder, id: String, version: Version, local: String?,
    valid: () -> Boolean) {
    val metadata = metadata(folder, version)
    val archive = File.createTempFile("udata-download-", ".zip", context.cacheDir)
    try {
      folder.download(version.name, archive)
      require(archive.length() == metadata.getLong("bytes") && SlotArchive.digest(archive) == metadata.getString("sha256")) {
        "Incomplete or damaged UDATA download"
      }
      val e = UserDataArchive.partition(context)
      val staged = UserDataArchive.stage(e, id, archive, version.state)
      try {
        UserDataArchive.withStoppedGuest(context) { current ->
          if (!valid() || UserDataArchive.version(current, id) != local) throw Deferred()
          UserDataArchive.install(current, id, staged)
        } ?: throw Deferred()
      } finally { staged.deleteRecursively() }
    } finally { archive.delete() }
  }

  private fun checkpoint(context: Context, id: String, connection: String): AtomicFile {
    val path = File(root(context), "checkpoints/${CalibrationStore.digest(connection)}-$id")
    path.parentFile?.mkdirs()
    return AtomicFile(path)
  }

  private fun readBase(record: AtomicFile): String = try {
    record.readFully().toString(Charsets.UTF_8).also { require(sha.matches(it)) }
  } catch (_: java.io.FileNotFoundException) { "" }

  private fun acknowledge(record: AtomicFile, base: String, valid: () -> Boolean) {
    if (!valid()) throw Deferred()
    val output = record.startWrite()
    try {
      output.write(base.toByteArray(Charsets.UTF_8))
      record.finishWrite(output)
    } catch (error: Exception) { record.failWrite(output); throw error }
  }
}
