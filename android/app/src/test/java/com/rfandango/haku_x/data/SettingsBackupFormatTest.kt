package com.rfandango.haku_x.data

import com.rfandango.haku_x.overlay.OverlayStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class SettingsBackupFormatTest {
  private fun sample(): SettingsBackupFormat.Snapshot = SettingsBackupFormat.Snapshot(
    mapOf(
      "x1box_prefs" to mapOf("app_theme" to "dark", "frame_rate_limit" to 120, "render_scale_fraction" to 1.5f,
        "console_clock_offset" to 123456789012L, "show_fps" to false, "upscale_filter" to "fsr", "aspect_ratio" to "21:9"),
      "per_game_settings" to mapOf("12345678.1/fps_limit" to "60", "12345678.1/upscale" to "fsr",
        "12345678.1/aspect" to "16:10", "path:folder/game/render_scale" to "2.5", "path:folder/game/aspect" to "3:2",
        "12345678.1/gpu_driver" to "system", "path:folder/game/gpu_driver" to "Unified-0.5.2.zip",
        "12345678.1/gyroscope_mode" to "steering", "12345678.1/gyroscope_sensitivity" to "150",
        "4541005B.2/touch_profile" to "racing", "4541005B.2/racing_gyro" to "true",
        "4541005B.2/racing_steering" to "arrows",
        "4541005B.2/racing_bindings" to "RIGHT_TRIGGER=A,LEFT_TRIGGER=RIGHT_STICK_DOWN",
        "12345678.1/racing_bindings" to "RIGHT_TRIGGER=RIGHT_STICK_UP,LEFT_TRIGGER=X"),
      "library_ui" to mapOf("covers" to true, "cover_size" to 2, LibraryPresentation.ASK_ON_LAUNCH to false,
        LibraryPresentation.CAROUSEL_COVER_SIZE to 0, LibraryPresentation.COMPACT_LIBRARY_BAR to true,
        "cover_titles" to false, LibraryPresentation.LIBRARY_HAPTICS to false),
    ),
    SettingsBackupFormat.files.associateWith { name -> when (name) {
      "overlay_layout.json" -> """{"version":2,"controls":{"A":{"x":0.8,"y":0.7,"r":0.072,"v":true,"o":0},"VISIBILITY":{"x":0.4,"y":0.2,"r":0.05,"v":false,"o":0}}}"""
      OverlayStore.SHOOTER_FILE -> """{"version":2,"controls":{"RIGHT_TRIGGER":{"x":0.88,"y":0.76,"r":0.085,"v":true,"o":0.5}}}"""
      OverlayStore.RACING_FILE -> """{"version":2,"controls":{"LEFT_TRIGGER":{"x":0.74,"y":0.84,"r":0.092,"v":true,"o":0.5}}}"""
      "experience-settings.json" -> """{"global":{"post_mask":3,"volume":75},"games":{"12345678.1":{"anisotropy":4},"87654321.2":{"volume":50}},"hotkeys":{"MENU":108,"QUICK_SAVE":${ShoulderShortcuts.suggested.getValue(HotkeyAction.QUICK_SAVE)}}}"""
      "hud-settings.json" -> """{"enabled":true,"size":12,"position":"TOP_RIGHT","background":0,"speed":true}"""
      "controllers.json" -> """{"slots":[{"mode":"auto","key":"","name":""}],"profiles":{"m:controller":{"deadzoneL":0.1,"bind":{"A":["k96"],"LS_X":["a0+"]}}},"names":{"m:controller":"Test pad"}}"""
      "game-comfort.json" -> """{"orientation":2,"minutes":10,"undo":1,"versions":1,"backup":1}"""
      "mod_choices.json" -> """{"12345678.1/60fps":true}"""
      else -> error(name)
    } }, "ru", 1795590000000L,
    mapOf(("a".repeat(64) + ".json") to """{"schema":1,"device":"${"b".repeat(64)}","options":{"scale":1.5,"fxaa":false,"upscale":"bilinear","fps":120}}"""),
  )
  @Test fun comfortSettingsAllowOlderArchivesAndRejectInvalidIntervals() {
    val old=root()
    old.getJSONObject("files").remove("game-comfort.json")
    assertNull(SettingsBackupFormat.decode(old.toString()).documents["game-comfort.json"])
    val invalid=root()
    invalid.getJSONObject("files").getJSONObject("game-comfort.json").put("minutes",7)
    rejects(invalid)
  }
  private fun root() = JSONObject(SettingsBackupFormat.encode(sample()))
  private fun rejects(root: JSONObject) = assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode(root.toString()) }

  @Test fun oldDetailsBecomesArcAndReelHasItsOwnBackupId() {
    val backup = sample()
    for ((id, view) in listOf("details" to LibraryView.ARC, "reel" to LibraryView.REEL)) {
      val prefs = backup.preferences.getValue("library_ui") + ("view" to id)
      val encoded = SettingsBackupFormat.encode(backup.copy(
        preferences = backup.preferences + ("library_ui" to prefs)))
      val restored = SettingsBackupFormat.decode(encoded).preferences.getValue("library_ui")["view"]
      assertEquals(view, LibraryView.entries.single { it.id == restored })
      assertTrue(view.isDrum)
      assertFalse(view.isCoverGrid)
    }
  }

  @Test fun oldAndNewThemesSurviveBackup() {
    val backup = sample()
    for (mode in listOf("graphite", "oled", "light", "dark", "system")) {
      val prefs = backup.preferences.getValue("x1box_prefs") + ("app_theme" to mode)
      val encoded = SettingsBackupFormat.encode(backup.copy(
        preferences = backup.preferences + ("x1box_prefs" to prefs)))
      assertEquals(mode, SettingsBackupFormat.decode(encoded).preferences.getValue("x1box_prefs")["app_theme"])
    }
  }

  @Test fun launchModesWrittenByTheLibrarySurviveBackup() {
    val backup = sample()
    for (mode in LibraryLaunchMode.entries) {
      val prefs = backup.preferences.getValue("library_ui") + mapOf(
        LibraryPresentation.LAUNCH_MODE to mode.id,
        LibraryPresentation.ASK_ON_LAUNCH to (mode != LibraryLaunchMode.START),
      )
      val encoded = SettingsBackupFormat.encode(backup.copy(
        preferences = backup.preferences + ("library_ui" to prefs)))
      assertEquals(prefs, SettingsBackupFormat.decode(encoded).preferences.getValue("library_ui"))
    }
  }

  @Test fun rejectsUnknownLibraryLaunchModesAndWrongTypes() {
    for (invalid in listOf("unsupported-mode", false)) {
      val backup = root()
      backup.getJSONObject("preferences").getJSONObject("library_ui")
        .put(LibraryPresentation.LAUNCH_MODE, invalid)
      rejects(backup)
    }
  }

  @Test fun perGameCompatibilitySettingsRetainManualModesAndAbsence() {
    val backup = sample()
    val overrides = backup.preferences.getValue("per_game_settings") + mapOf(
      "5553001D.1/ram_mb" to "64", "5553001D.1/read_timing" to "off", "5553001D.2/read_timing" to "on")
    val encoded = SettingsBackupFormat.encode(backup.copy(
      preferences = backup.preferences + ("per_game_settings" to overrides)))
    val restored = SettingsBackupFormat.decode(encoded).preferences.getValue("per_game_settings")
    assertEquals("64", restored["5553001D.1/ram_mb"])
    assertEquals("off", restored["5553001D.1/read_timing"])
    assertEquals("on", restored["5553001D.2/read_timing"])
    assertFalse(restored.containsKey("5553001D.2/ram_mb"))
  }

  @Test fun allSettingsRoundTripRetainsTypesEveryGameAndInvisibleControls() {
    val restored = SettingsBackupFormat.decode(SettingsBackupFormat.encode(sample()))
    assertEquals(sample().preferences, restored.preferences)
    assertTrue(restored.preferences.getValue("x1box_prefs").getValue("render_scale_fraction") is Float)
    assertTrue(restored.preferences.getValue("x1box_prefs").getValue("console_clock_offset") is Long)
    assertEquals(4, restored.gameCount)
    assertEquals("ru", restored.language)
    val hotkeys = JSONObject(restored.documents.getValue("experience-settings.json")!!).getJSONObject("hotkeys")
    assertEquals(108, hotkeys.getInt("MENU"))
    assertEquals(ShoulderShortcuts.suggested.getValue(HotkeyAction.QUICK_SAVE), hotkeys.getInt("QUICK_SAVE"))
    val controls = JSONObject(restored.documents.getValue("overlay_layout.json")!!).getJSONObject("controls")
    assertEquals(0.0, controls.getJSONObject("A").getDouble("o"), 0.0)
    assertEquals(0.4, controls.getJSONObject("VISIBILITY").getDouble("x"), 0.0)
    assertFalse(controls.getJSONObject("VISIBILITY").getBoolean("v"))
    val shooter = JSONObject(restored.documents.getValue(OverlayStore.SHOOTER_FILE)!!).getJSONObject("controls")
    assertEquals(0.76, shooter.getJSONObject("RIGHT_TRIGGER").getDouble("y"), 0.0)
    val racing = JSONObject(restored.documents.getValue(OverlayStore.RACING_FILE)!!).getJSONObject("controls")
    assertEquals(0.84, racing.getJSONObject("LEFT_TRIGGER").getDouble("y"), 0.0)
    assertEquals(sample().performance.keys, restored.performance.keys)
  }

  @Test fun missingPrivateFilesRepresentDefaultSettings() {
    val snapshot = sample().copy(documents = SettingsBackupFormat.files.associateWith { null }, performance = emptyMap())
    assertEquals(snapshot, SettingsBackupFormat.decode(SettingsBackupFormat.encode(snapshot)))
  }

  @Test fun touchMacrosSurviveBackupAndInvalidButtonListsAreRejected() {
    val root = root()
    val file = root.getJSONObject("files").getJSONObject(OverlayStore.SHOOTER_FILE)
    val combo = JSONObject("""{"x":0.5,"y":0.6,"r":0.057,"v":true,"o":0.7,"buttons":["X","Y"]}""")
    file.put("version", 3).getJSONObject("controls").put("MACRO_1", combo)
    val decoded = SettingsBackupFormat.decode(root.toString())
    val backup = SettingsBackupFormat.decode(SettingsBackupFormat.encode(decoded))
    val restored = JSONObject(backup.documents.getValue(OverlayStore.SHOOTER_FILE)!!)
    assertEquals("Y", restored.getJSONObject("controls").getJSONObject("MACRO_1").getJSONArray("buttons").getString(1))

    for (buttons in listOf(listOf("X"), listOf("X", "X"), listOf("X", "UNKNOWN"), listOf("X", "RIGHT_STICK_UP"))) {
      combo.put("buttons", JSONArray(buttons))
      rejects(root)
    }
  }

  @Test fun oldBackupWithoutOptionalFieldsStillOpens() {
    val old = root()
    old.getJSONObject("files").remove(OverlayStore.SHOOTER_FILE)
    old.getJSONObject("files").remove(OverlayStore.RACING_FILE)
    old.getJSONObject("preferences").getJSONObject("library_ui").remove(LibraryPresentation.ASK_ON_LAUNCH)
    val restored = SettingsBackupFormat.decode(old.toString())
    assertNull(restored.documents.getValue(OverlayStore.SHOOTER_FILE))
    assertFalse(JSONObject(SettingsBackupFormat.encode(restored)).getJSONObject("files").has(OverlayStore.SHOOTER_FILE))
    assertNull(restored.documents.getValue(OverlayStore.RACING_FILE))
    assertFalse(LibraryPresentation.ASK_ON_LAUNCH in restored.preferences.getValue("library_ui"))
  }

  @Test fun physicalMacrosSurviveBackupAndRejectStickOutputs() {
    val root = root()
    val profile = root.getJSONObject("files").getJSONObject("controllers.json")
      .getJSONObject("profiles").getJSONObject("m:controller")
    val macros = JSONObject("""{"k103":["X","Y"]}""")
    profile.put("macros", macros)
    val backup = SettingsBackupFormat.decode(root.toString())
    val restored = SettingsBackupFormat.decode(SettingsBackupFormat.encode(backup))
    val json = JSONObject(restored.documents.getValue("controllers.json")!!)
    val pad = PadProfile.fromJson(json.getJSONObject("profiles").getJSONObject("m:controller"))
    assertEquals(setOf(XInput.X, XInput.Y), pad.macros[Binding.Key(103)])
    macros.put("k103", JSONArray(listOf("X", "LS_X")))
    rejects(root)
  }

  @Test fun devicePathsPermissionsAndSetupFlagsCannotBeImported() {
    for (key in listOf("setup_complete", "gamesFolders", "dvdUri", "hddPath", "driver_path")) {
      val root = root(); root.getJSONObject("preferences").getJSONObject("x1box_prefs").put(key, "content://untrusted")
      rejects(root)
    }
  }

  @Test fun fileNamesCannotEscapeKnownSettingsFiles() {
    val root = root(); root.getJSONObject("files").put("../native/hdd/eeprom.bin", JSONObject())
    rejects(root)
    val other = root(); other.getJSONObject("performance").put("../elsewhere.json", JSONObject())
    rejects(other)
  }

  @Test fun wrongPrimitiveTypesFractionalIntegersAndOutOfRangeValuesAreRejected() {
    for (bad in listOf<Any>("120", 60.5, -1, 241, true)) {
      val root = root(); root.getJSONObject("preferences").getJSONObject("x1box_prefs").put("frame_rate_limit", bad)
      rejects(root)
    }
    val root = root(); root.getJSONObject("preferences").getJSONObject("per_game_settings").put("12345678.1/render_scale", "99")
    rejects(root)
  }

  @Test fun driverOverrideMustBeAPackageIdAndGyroscopeValuesMustBeSupported() {
    for ((key, value) in listOf("gpu_driver" to "../driver.zip", "gpu_driver" to "content://driver.zip",
      "gyroscope_mode" to "unknown", "gyroscope_sensitivity" to "300")) {
      val root = root()
      root.getJSONObject("preferences").getJSONObject("per_game_settings").put("12345678.1/$key", value)
      rejects(root)
    }
  }

  @Test fun malformedControlGeometryAndOpacityAreRejectedBeforeRestore() {
    for ((field, value) in listOf("x" to -0.01, "y" to 1.1, "r" to 0.0, "o" to -0.1, "o" to 1.1)) {
      val root = root(); root.getJSONObject("files").getJSONObject("overlay_layout.json").getJSONObject("controls").getJSONObject("A").put(field, value)
      rejects(root)
    }
  }

  @Test fun invalidEffectAndControllerValuesAreRejected() {
    val root = root(); root.getJSONObject("files").getJSONObject("experience-settings.json").getJSONObject("global").put("anisotropy", 3)
    rejects(root)
    val other = root(); other.getJSONObject("files").getJSONObject("controllers.json").getJSONObject("profiles")
      .getJSONObject("m:controller").put("deadzoneL", 4)
    rejects(other)
  }

  @Test fun malformedSectionsCannotSilentlyResetEffectsOrMappings() {
    for ((name, field) in listOf("experience-settings.json" to "global", "experience-settings.json" to "games",
      "controllers.json" to "profiles", "controllers.json" to "slots")) {
      val root = root(); root.getJSONObject("files").getJSONObject(name).put(field, "broken")
      rejects(root)
    }
  }

  @Test fun wrongFormatNewerVersionTruncatedOrTrailingDataCannotBeApplied() {
    val root = root(); root.put("version", 2); rejects(root)
    root.put("version", 1).put("format", "HakuX-Mali-profile"); rejects(root)
    val text = SettingsBackupFormat.encode(sample())
    assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode(text.dropLast(2)) }
    assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode(text + " garbage") }
  }

  @Test fun largeOrDeepInputIsBoundedBeforeJsonParsing() {
    assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.read(ByteArrayInputStream(ByteArray(SettingsBackupFormat.MAX_BYTES + 1))) }
    assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode("[".repeat(25) + "]".repeat(25)) }
  }

  @Test fun platformJsonExtensionsCannotBypassThePreflightScan() {
    val text = SettingsBackupFormat.encode(sample())
    for (suffix in listOf(", /* comment */ \"extra\": 0", ", 'extra': 0", ", # comment\n\"extra\": 0", "\u0000")) {
      assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode(text.dropLast(1) + suffix + "}") }
    }
  }

  @Test fun readerAcceptsShortReadsAndRoundTripsUtf8() {
    val original = sample().copy(preferences = sample().preferences + ("x1box_prefs" to
      (sample().preferences.getValue("x1box_prefs") + ("network_lan_peers" to "сервер:3141"))))
    val bytes = SettingsBackupFormat.encode(original).toByteArray(Charsets.UTF_8)
    val input = object : ByteArrayInputStream(bytes) {
      override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(7, len))
    }
    assertEquals(original.preferences, SettingsBackupFormat.read(input).preferences)
  }

  @Test fun failedWriteRollsBackPartiallyWrittenStepAndEarlierChanges() {
    val values = mutableMapOf("prefs" to "old prefs", "layout" to "old layout", "later" to "unchanged")
    val changes = listOf(
      SettingsRestoreTransaction.Change({ values["prefs"] = "new" }, { values["prefs"] = "old prefs" }),
      SettingsRestoreTransaction.Change({ values["layout"] = "partial"; throw IOException("disk full") }, { values["layout"] = "old layout" }),
      SettingsRestoreTransaction.Change({ values["later"] = "must not run" }, { fail("Untouched data must not be changed") }),
    )
    assertThrows(IOException::class.java) { SettingsRestoreTransaction.run(changes) }
    assertEquals(mapOf("prefs" to "old prefs", "layout" to "old layout", "later" to "unchanged"), values)
  }

  @Test fun rollbackContinuesWhenOneUndoFailsAndKeepsOriginalError() {
    var restoredFirst = false
    val original = IOException("original")
    val thrown = assertThrows(IOException::class.java) { SettingsRestoreTransaction.run(listOf(
      SettingsRestoreTransaction.Change({}, { restoredFirst = true }),
      SettingsRestoreTransaction.Change({ throw original }, { throw IOException("undo failed") }),
    )) }
    assertSame(original, thrown); assertTrue(restoredFirst); assertEquals(1, thrown.suppressed.size)
  }
}
