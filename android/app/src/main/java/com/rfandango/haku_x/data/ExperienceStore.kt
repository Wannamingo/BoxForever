package com.rfandango.haku_x.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/** UI writes atomically; the game reads afresh on resume. No per-frame disk access. */
class ExperienceStore(context: Context) {
  private val file = AtomicFile(File(context.filesDir, "experience-settings.json"))
  private val lockFile = File(context.filesDir, "experience-settings.lock")

  // AtomicFile.openRead() may recover the backup or remove an orphaned staging file.
  // Readers and writers therefore take the same lock, separate from the renamed file.
  private fun <T> locked(block: () -> T): T = synchronized(PROCESS_LOCK) {
    RandomAccessFile(lockFile, "rw").use { handle ->
      handle.channel.lock().use { block() }
    }
  }

  private fun readLocked(): JSONObject {
    return try {
      file.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
    } catch (e: FileNotFoundException) {
      if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw e
      JSONObject()
    }
  }

  private fun read(): JSONObject = runCatching { locked { readLocked() } }.getOrElse { JSONObject() }

  internal fun backupText(): String? = locked {
    if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) null else readLocked().toString()
  }

  internal fun restoreBackup(text: String?) = locked {
    if (text == null) file.delete() else {
      val bytes = text.toByteArray(Charsets.UTF_8)
      val output = file.startWrite()
      try {
        output.write(bytes); file.finishWrite(output)
        check(file.openRead().use { it.readBytes().contentEquals(bytes) })
      } catch (e: Exception) { file.failWrite(output); throw e }
    }
  }

  private fun section(json: JSONObject, game: String?) =
    if (game == null) json.optJSONObject("global") else json.optJSONObject("games")?.optJSONObject(game)

  fun own(game: String?): Map<ExperienceSetting, Int> {
    val data = section(read(), game) ?: return emptyMap()
    return ExperienceSetting.entries.mapNotNull { s ->
      if (data.has(s.key)) s to s.sanitize(data.optInt(s.key, s.default)) else null
    }.toMap()
  }

  fun effective(game: String? = null): ExperienceOptions {
    val data = read()
    val global = section(data, null)
    val local = game?.let { section(data, it) }
    // Older layouts store custom opacity on the jewel itself. Only override an explicit preference.
    val fields = ExperienceSetting.entries.filter { it != ExperienceSetting.MENU_OPACITY ||
      local?.has(it.key) == true || global?.has(it.key) == true }
    return ExperienceOptions(fields.associateWith { s ->
      s.sanitize(if (local?.has(s.key) == true) local.optInt(s.key, s.default)
        else global?.optInt(s.key, s.default) ?: s.default)
    })
  }

  fun set(setting: ExperienceSetting, value: Int?, game: String? = null) = setAll(mapOf(setting to value), game)

  internal fun fastForwardEffects(): FastForwardEffects {
    val effects = read().optJSONObject("fast_forward_effects") ?: return FastForwardEffects()
    return FastForwardEffects(
      sound = FastForwardSound.entries.firstOrNull { it.id == effects.optString("sound") } ?: FastForwardSound.GAME,
      track = effects.optString("track").takeUnless { it.isBlank() },
      vhs = effects.optBoolean("vhs"),
    )
  }

  internal fun setFastForwardEffects(effects: FastForwardEffects) = update { json ->
    json.put("fast_forward_effects", JSONObject()
      .put("sound", effects.sound.id)
      .put("track", effects.track)
      .put("vhs", effects.vhs))
  }

  /** A shader dialog commits once, after Apply; Cancel performs no file writes. */
  fun setAll(values: Map<ExperienceSetting, Int?>, game: String? = null) {
    if (values.isEmpty()) return
    update { json ->
      val parent = if (game == null) json else json.optJSONObject("games") ?: JSONObject().also { json.put("games", it) }
      val key = game ?: "global"
      val target = parent.optJSONObject(key) ?: JSONObject().also { parent.put(key, it) }
      for ((setting, value) in values) {
        if (value == null) target.remove(setting.key) else target.put(setting.key, setting.sanitize(value))
      }
    }
  }

  private fun slangSelection(data: JSONObject?, game: String?): String? {
    val value = if (game == null) data?.optString("global") else data?.optJSONObject("games")?.optString(game)
    return value?.takeIf { it == SlangPresets.BUILTIN || SlangPresets.validId(it) }
  }

  internal fun ownSlangPreset(game: String?): String? = slangSelection(read().optJSONObject("slang"), game)

  internal fun slangPreset(game: String?): String? {
    val slang = read().optJSONObject("slang")
    return slangSelection(slang, game) ?: slangSelection(slang, null)
  }

  internal fun selectFilter(game: String, mode: Int, preset: String?) = update { root ->
    require(ExperienceSetting.POST_SHADER.accepts(mode))
    require(preset == null || SlangPresets.validId(preset))
    fun JSONObject.child(name: String) = optJSONObject(name) ?: JSONObject().also { put(name,it) }
    root.child("games").child(game).put(ExperienceSetting.POST_SHADER.key,mode)
    root.child("slang").child("games").put(game,preset ?: SlangPresets.BUILTIN)
  }

  internal fun setSlangPreset(game: String?, id: String?) {
    require(id == null || id == SlangPresets.BUILTIN || SlangPresets.validId(id))
    update { json ->
      val slang = json.optJSONObject("slang") ?: JSONObject().also { json.put("slang", it) }
      val values = if (game == null) slang else {
        slang.optJSONObject("games") ?: JSONObject().also { slang.put("games", it) }
      }
      if (id == null) values.remove(game ?: "global") else values.put(game ?: "global", id)
    }
  }

  internal fun removeSlangPresets(ids: Set<String>) {
    if (ids.isEmpty()) return
    removeSlangSelections { it in ids }
  }

  internal fun removeAllImportedSlangPresets() = removeSlangSelections { SlangPresets.validId(it) }

  private fun removeSlangSelections(matches: (String) -> Boolean) {
    update { json ->
      val slang = json.optJSONObject("slang") ?: return@update
      if (matches(slang.optString("global"))) slang.remove("global")
      val games = slang.optJSONObject("games") ?: return@update
      val keys = games.keys()
      while (keys.hasNext()) {
        if (matches(games.optString(keys.next()))) keys.remove()
      }
    }
  }

  fun clear(game: String) = update {
    it.optJSONObject("gameKeys")?.remove(game)
    it.optJSONObject("games")?.remove(game)
    it.optJSONObject("slang")?.optJSONObject("games")?.remove(game)
    Unit
  }
  fun hotkeys(game: String? = null): Map<HotkeyAction, Int> {
    return resolvedKeys(read(),game)
  }

  private fun resolvedKeys(json:JSONObject,game:String?):Map<HotkeyAction,Int> {
    val result=bindings(json.optJSONObject("hotkeys") ?: JSONObject()).toMutableMap()
    val local=game?.let { json.optJSONObject("gameKeys")?.optJSONObject(it) } ?: return result
    for(action in HotkeyAction.entries) if(local.has(action.name)) {
      val code=local.optInt(action.name,0).takeIf { validHotkey(it) } ?: continue
      result.keys.forEach { other ->
        if(other!=action && ShoulderShortcuts.conflict(action,code,other,result.getValue(other))) result[other]=0
      }
      result[action]=code
    }
    // A local direct Select or Start must not be stolen by the implicit global shortcut.
    if (!local.has(HotkeyAction.MENU.name) && json.optJSONObject("hotkeys")?.has(HotkeyAction.MENU.name) != true &&
      result[HotkeyAction.MENU] == MenuPolicy.SELECT_START &&
      MenuPolicy.defaultShortcut(result.filterKeys { it != HotkeyAction.MENU }.values) == 0) result[HotkeyAction.MENU] = 0
    return result
  }
  private fun bindings(data: JSONObject): Map<HotkeyAction, Int> {
    val defaultLoupe = if (HotkeyAction.entries.any {
        it != HotkeyAction.LOUPE && data.optInt(it.name) == LOUPE_KEY
      }) 0 else LOUPE_KEY
    return HotkeyAction.entries.associateWith { action ->
      val default = when (action) {
        HotkeyAction.LOUPE -> defaultLoupe
        HotkeyAction.MENU -> MenuPolicy.defaultShortcut(HotkeyAction.entries.map { data.optInt(it.name) })
        else -> 0
      }
      data.optInt(action.name, default).takeIf { validHotkey(it) } ?: 0
    }
  }
  fun resetKeys(game: String) = update { it.optJSONObject("gameKeys")?.remove(game); Unit }
  fun bind(action: HotkeyAction, code: Int, game: String? = null) = update { root ->
    changeBinding(root,game,action,code)
  }

  internal fun applySlotShortcuts(game: String?) = update { root ->
    for ((action, code) in ShoulderShortcuts.slots) changeBinding(root,game,action,code)
  }
  internal fun applyShoulderShortcuts(game: String? = null) = update { root ->
    for ((action, code) in ShoulderShortcuts.suggested) changeBinding(root,game,action,code)
  }

  private fun changeBinding(root:JSONObject,game:String?,action: HotkeyAction,code:Int) {
    require(validHotkey(code))
    val global=root.optJSONObject("hotkeys") ?: JSONObject().also { root.put("hotkeys",it) }
    val data=if(game==null) global else {
      val games=root.optJSONObject("gameKeys") ?: JSONObject().also { root.put("gameKeys",it) }
      games.optJSONObject(game) ?: JSONObject().also { games.put(game,it) }
    }
    for((other,bound) in resolvedKeys(root,game)) {
      if(other!=action && ShoulderShortcuts.conflict(action,code,other,bound)) data.put(other.name,0)
    }
    if(game!=null && code!=0 && bindings(global)[action]==code) data.remove(action.name)
    else data.put(action.name,code)
  }

  fun export(game: String?): String {
    val options = section(read(), game) ?: JSONObject()
    return JSONObject().put("format", "HakuX-Mali-settings").put("version", 1)
      .put("options", options).toString(2)
  }
  /** Imports only known, bounded settings. Files/URIs, drivers and saves are never imported. */
  fun importProfile(text: String, game: String?) {
    require(text.length <= 65536)
    val source = JSONObject(text)
    require(source.optString("format") == "HakuX-Mali-settings" && source.optInt("version") == 1)
    val options = source.getJSONObject("options")
    val known = ExperienceSetting.entries.mapNotNull { s ->
      if (options.has(s.key)) s to s.sanitize(options.getInt(s.key)) else null
    }
    update { json ->
      val parent = if (game == null) json else json.optJSONObject("games") ?: JSONObject().also { json.put("games", it) }
      val target = JSONObject(); known.forEach { (s,v) -> target.put(s.key, v) }
      parent.put(game ?: "global", target)
    }
  }

  private fun update(block: (JSONObject) -> Unit) = locked {
    val data = readLocked()
    block(data)
    val output = file.startWrite()
    try { output.write(data.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
    catch (e: Exception) { file.failWrite(output); throw e }
  }
  companion object {
    private val PROCESS_LOCK = Any()
    // These keys are offered as combinations with Select.
    private const val LOUPE_KEY = 107 // KEYCODE_BUTTON_THUMBR
    val HOTKEY_KEYS = setOf(108, 102, 103, 96, 97, 99, 100, 106, 107)
    val REWIND_DIRECT_KEYS = setOf(102, 103, 99, 100, 106, 107)
    fun validHotkey(code: Int) = code == 0 || code in HOTKEY_KEYS || ShoulderShortcuts.valid(code) ||
      code < 0 && ShortcutButton.valid(-code)
  }
}
