package com.rfandango.haku_x.ui.mods

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CalibrationStore
import com.rfandango.haku_x.data.GameMods
import com.rfandango.haku_x.data.ModCatalog
import com.rfandango.haku_x.data.ModChoices
import com.rfandango.haku_x.data.ModFile
import com.rfandango.haku_x.data.ModFileConflict
import com.rfandango.haku_x.data.ModFiles
import com.rfandango.haku_x.data.UserModPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class ModsViewModel(private val app: Application) : AndroidViewModel(app) {
  data class Page(
    val key: String = "",
    val game: GameMods = GameMods(emptyList(), emptyList()),
    val hasUserContent: Boolean = false,
    val enabledMods: Set<String> = emptySet(),
    val conflicts: List<ModFileConflict> = emptyList(),
  )

  private data class Index(val game: GameMods, val hasUserContent: Boolean, val files: List<ModFile<Unit>>) {
    fun page(key: String, snapshot: ModChoices.Snapshot): Page {
      val enabled = game.mods.filter { snapshot.mod(it.id) }.mapTo(mutableSetOf()) { it.id }
      val conflicts = ModFiles.conflicts(files.filter { it.mod.id in enabled }, snapshot.files)
      return Page(key, game, hasUserContent, enabled, conflicts)
    }
  }

  private val _page = MutableStateFlow(Page())
  val page = _page.asStateFlow()
  private val _busy = MutableStateFlow(false)
  val busy = _busy.asStateFlow()
  private val _notice = MutableStateFlow<String?>(null)
  val notice = _notice.asStateFlow()
  private var index: Index? = null
  /** The regions the disc is made for (XboxDisc.regions): which of the region-tagged mods are its. */
  private var regions = 0
  private var request = 0
  private var writing = false

  fun clearNotice() { _notice.value = null }

  private fun readIndex(key: String): Index {
    val game = ModCatalog.load(app, key, regions)
    val hasUserContent = game.mods.any { it.id.startsWith(UserModPack.PREFIX) } ||
      UserModPack.cheats(ModCatalog.userRoot(app), key).isNotEmpty()
    val files = game.mods.flatMap { mod -> ModCatalog.paths(app, key, mod.id).map { ModFile(mod, it, Unit) } }
    return Index(game, hasUserContent, files)
  }

  fun load(key: String, discRegions: Int) {
    val token = ++request
    regions = discRegions
    index = null
    if (_page.value.key != key) _page.value = Page()
    viewModelScope.launch {
      val result = withContext(Dispatchers.IO) {
        runCatching { readIndex(key).let { it to it.page(key, ModChoices(app, key).snapshot()) } }
      }
      if (token != request) return@launch
      result.onSuccess { (updated, page) -> index = updated; _page.value = page }
        .onFailure(::showFailure)
    }
  }

  private fun change(key: String, reindex: Boolean = true, action: (ModChoices) -> Unit) {
    val current = index ?: return
    if (writing || _page.value.key != key) return
    val token = request
    writing = true
    _busy.value = reindex
    viewModelScope.launch {
      val result = withContext(Dispatchers.IO) {
        runCatching {
          if (reindex) check(CalibrationStore.activeGame(app) == null) { app.getString(R.string.game_mods_stop_game) }
          val choices = ModChoices(app, key)
          action(choices)
          val updated = if (reindex) readIndex(key) else current
          updated to updated.page(key, choices.snapshot())
        }
      }
      if (token == request) {
        result.onSuccess { (updated, page) ->
          index = updated
          _page.value = page
          if (reindex) _notice.value = app.getString(R.string.game_mods_updated)
        }.onFailure(::showFailure)
      }
      writing = false
      _busy.value = false
    }
  }

  private fun showFailure(error: Throwable) {
    _notice.value = app.getString(R.string.game_operation_failed, error.message ?: error.javaClass.simpleName)
  }

  fun setMod(key: String, id: String, enabled: Boolean) = change(key, reindex = false) { it.setMod(id, enabled) }

  fun chooseFile(key: String, path: String, id: String?) {
    val conflict = _page.value.conflicts.find { it.key == path } ?: return
    if (id != null && conflict.providers.none { it.id == id }) return
    change(key, reindex = false) { it.setFile(path, id) }
  }

  fun install(key: String, uri: Uri, cheats: Boolean) = change(key) { choices ->
    app.contentResolver.openInputStream(uri)!!.use { input ->
      if (cheats) UserModPack.installCheats(ModCatalog.userRoot(app), key, input)
      else UserModPack.install(ModCatalog.userRoot(app), key, input)
    }
    // Imported code is always opt-in, even when its name matches a previously enabled cheat.
    UserModPack.mods(ModCatalog.userRoot(app), key).forEach { choices.setMod(it.id, false) }
    UserModPack.cheats(ModCatalog.userRoot(app), key).forEach { choices.setCheat(it.name, false) }
  }

  fun addCheat(key: String, name: String, code: String, once: Boolean) = change(key) { choices ->
    val cleanName = name.trim()
    val existing = ModCatalog.load(app, key, regions).cheats
    require(existing.size < 256 && existing.none { it.name.equals(cleanName, ignoreCase = true) }) {
      app.getString(R.string.cheat_name_or_limit)
    }
    UserModPack.addCheat(ModCatalog.userRoot(app), key, cleanName, code, once)
    choices.setCheat(cleanName, false)
  }

  /** Patch lines the user typed (a whole mod.txt works too): a mod of their own, off until they turn it on. */
  fun addMod(key: String, name: String, patches: String) = change(key) { choices ->
    val id = UserModPack.addMod(ModCatalog.userRoot(app), key, name, patches)
    choices.setMod(id, false)
  }

  fun removeJmp(key: String, id: String) = change(key) { choices ->
    UserModPack.removeJmp(ModCatalog.userRoot(app), key, id)
    if (choices.snapshot().files["default.xbe"] == id) choices.setFile("default.xbe", null)
    choices.setMod(id, false)
  }

  fun removeUserContent(key: String) = change(key) { choices ->
    val root = ModCatalog.userRoot(app)
    UserModPack.mods(root, key).forEach { choices.setMod(it.id, false) }
    UserModPack.cheats(root, key).forEach { choices.setCheat(it.name, false) }
    val dir = File(root, key.uppercase(Locale.ROOT))
    check(!dir.exists() || dir.deleteRecursively()) { "Cannot remove user mods" }
  }
}
