package com.rfandango.haku_x.ui.settings

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.LegacyMigration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LegacyMigrationViewModel(app: Application) : AndroidViewModel(app) {
  data class Work(val label: Int, val fraction: Float? = null)
  data class State(
    val archive: LegacyMigration.Archive? = null,
    val settings: LegacyMigration.Settings? = null,
    val disk: LegacyMigration.DiskMode = LegacyMigration.DiskMode.SKIP,
    val importSlots: Boolean = true,
    val backup: Boolean = true,
    val work: Work? = null,
    val error: Int? = null,
    val result: LegacyMigration.Result? = null,
  ) {
    val canApply: Boolean get() {
      val preview = archive?.preview
      return settings != null || preview != null && (importSlots && preview.imports > 0 || when (disk) {
        LegacyMigration.DiskMode.MERGE -> preview.merge.moves.isNotEmpty()
        LegacyMigration.DiskMode.REPLACE -> preview.replace.isNotEmpty()
        LegacyMigration.DiskMode.SKIP -> false
      })
    }
  }

  private val migration = LegacyMigration(app)
  private val mutable = MutableStateFlow(State())
  val state = mutable.asStateFlow()

  fun open() {
    if (LegacyMigration.pending(getApplication())) run(R.string.migration_recovering, R.string.migration_recovery_failed) {
      migration.recoverAtStart()
    }
  }

  fun readArchive(uri: Uri) = run(R.string.migration_reading_zip, R.string.migration_invalid_zip) { progress ->
    val next = migration.readArchive(uri, progress)
    val old = state.value.archive
    mutable.update {
      it.copy(archive = next, disk = when {
        next.preview.replace.isNotEmpty() && !next.preview.existingDisk -> LegacyMigration.DiskMode.REPLACE
        next.preview.merge.moves.isNotEmpty() -> LegacyMigration.DiskMode.MERGE
        else -> LegacyMigration.DiskMode.SKIP
      }, importSlots = true)
    }
    old?.let(migration::discard)
  }

  fun readSettings(uri: Uri) = run(R.string.migration_reading_json, R.string.migration_invalid_json) {
    val next = migration.readSettings(uri)
    mutable.update { it.copy(settings = next) }
  }

  fun disk(value: LegacyMigration.DiskMode) = mutable.update { it.copy(disk = value) }
  fun slots(value: Boolean) = mutable.update { it.copy(importSlots = value) }
  fun backup(value: Boolean) = mutable.update { it.copy(backup = value) }
  fun removeSettings() = mutable.update { it.copy(settings = null, error = null) }

  fun removeArchive() = run(R.string.migration_working, R.string.migration_failed) {
    state.value.archive?.let(migration::discard)
    mutable.update { it.copy(archive = null, disk = LegacyMigration.DiskMode.SKIP) }
  }

  fun apply(folder: Uri?) {
    val selection = state.value
    if (!selection.canApply || (selection.backup && folder == null)) return
    val work = if (folder != null) R.string.migration_backing_up else R.string.migration_working
    run(work, R.string.migration_failed) { progress ->
      try {
        val result = migration.apply(selection.archive, selection.settings, selection.disk, selection.importSlots, folder, progress)
        selection.archive?.let(migration::discard)
        mutable.update { it.copy(archive = null, settings = null, result = result) }
      } catch (changed: LegacyMigration.PreviewChanged) {
        val archive = selection.archive?.let(migration::refresh)
        val settings = selection.settings?.let(migration::refresh)
        mutable.update {
          it.copy(archive = archive, settings = settings, disk = LegacyMigration.DiskMode.SKIP, error = R.string.migration_changed)
        }
      }
    }
  }

  fun close() {
    if (state.value.work != null) return
    val archive = state.value.archive
    mutable.value = State()
    if (archive != null) viewModelScope.launch(Dispatchers.IO) { migration.discard(archive) }
  }

  private fun run(label: Int, failure: Int, task: ((Long, Long, String) -> Unit) -> Unit) {
    if (state.value.work != null) return
    mutable.update { it.copy(work = Work(label), error = null) }
    viewModelScope.launch {
      try {
        withContext(Dispatchers.IO) {
          var lastUpdate = 0L
          task { done, total, _ ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastUpdate >= 150) {
              lastUpdate = now
              val fraction = if (total > 0) (done.toDouble() / total).toFloat().coerceIn(0f, 1f) else null
              mutable.update { it.copy(work = Work(label, fraction)) }
            }
          }
        }
      } catch (cancel: CancellationException) { throw cancel }
      catch (error: Exception) {
        val message = when {
          LegacyMigration.pending(getApplication()) -> R.string.migration_recovery_failed
          error is LegacyMigration.GameRunning -> R.string.settings_backup_game_running
          error is LegacyMigration.SafetyCopyFailed -> R.string.migration_backup_failed
          else -> failure
        }
        Log.w("boxforever-migration", "Transfer step failed", error)
        mutable.update { it.copy(error = message) }
      } finally {
        mutable.update { it.copy(work = null) }
      }
    }
  }
}
