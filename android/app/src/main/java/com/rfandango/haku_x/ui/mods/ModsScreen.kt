package com.rfandango.haku_x.ui.mods

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.net.Uri
import android.content.Intent
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.ModInfo
import com.rfandango.haku_x.data.UserModPack
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.ui.library.GameDeltaDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.ui.common.ActionItem
import com.rfandango.haku_x.ui.common.ConfirmDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CheatHints
import com.rfandango.haku_x.data.ModChoices
import com.rfandango.haku_x.ui.common.EmptyText
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.rfandango.haku_x.ui.common.SubScreen
import com.rfandango.haku_x.ui.common.SwitchItem

/**
 * One disc's mods and cheats (the repository's mods/ folder): each on or
 * off. Mods take the next start; cheats also turn on and off in the game's
 * menu while it runs.
 */
@Composable
fun ModsScreen(gameKey: String, title: String, regions: Int, onBack: () -> Unit, vm: ModsViewModel = viewModel(),
  source: Game? = null, disc: DiscInfo? = null) {
  val context = LocalContext.current
  val page by vm.page.collectAsStateWithLifecycle()
  val current = page.takeIf { it.key == gameKey } ?: ModsViewModel.Page()
  val game = current.game
  val busy by vm.busy.collectAsStateWithLifecycle()
  val notice by vm.notice.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(gameKey, regions) { vm.load(gameKey, regions) }
  LaunchedEffect(notice) { notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
  var pending by rememberSaveable { mutableStateOf<String?>(null) }
  var importingCheats by rememberSaveable { mutableStateOf(false) }
  var editingCheat by rememberSaveable(gameKey) { mutableStateOf(false) }
  var addingMod by rememberSaveable(gameKey) { mutableStateOf(false) }
  var modName by rememberSaveable(gameKey) { mutableStateOf("") }
  var modPatches by rememberSaveable(gameKey) { mutableStateOf("") }
  var cheatName by rememberSaveable(gameKey) { mutableStateOf("") }
  var cheatCode by rememberSaveable(gameKey) { mutableStateOf("") }
  var oneShot by rememberSaveable(gameKey) { mutableStateOf(false) }
  var removeJmp by remember(gameKey) { mutableStateOf<ModInfo?>(null) }
  var remove by rememberSaveable { mutableStateOf(false) }
  val pickMod = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) { importingCheats = false; pending = uri.toString() }
  }
  val pickCheats = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) { importingCheats = true; pending = uri.toString() }
  }
  val hints = CheatHints.forGame(context, gameKey)
  var shownHint by rememberSaveable(gameKey) { mutableStateOf<Int?>(null) }
  val choices = remember(gameKey) { ModChoices(context, gameKey) }
  var showConflicts by rememberSaveable(gameKey) { mutableStateOf(false) }
  val cheats = remember(gameKey, game) {
    mutableStateMapOf<String, Boolean>().apply { game.cheats.forEach { put(it.name, choices.cheat(it.name)) } }
  }

  var catalog by rememberSaveable(gameKey) { mutableStateOf(false) }
  var importingPatch by rememberSaveable(gameKey) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  if (importingPatch && source != null && disc != null) {
    GameDeltaDialog(source, disc) {
      importingPatch = false
      vm.load(gameKey, regions)
    }
  }

  if (catalog && source != null && disc != null) {
    key(gameKey, source.uri) {
      JmpCatalogScreen(source, disc, current, onBack = { catalog = false },
        reload = { vm.load(gameKey, regions) }, toggle = { id, enabled -> vm.setMod(gameKey, id, enabled) })
    }
    return
  }

  if (showConflicts) {
    BackHandler { showConflicts = false }
    ModConflictList(title, current.conflicts, snackbar, onBack = { showConflicts = false }) { path, id ->
      vm.chooseFile(gameKey, path, id)
    }
    return
  }

  SubScreen(title = stringResource(R.string.mods_title), subtitle = title, onBack = onBack, snackbar = snackbar) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
      Hint(stringResource(R.string.game_mods_format, gameKey))
      ActionItem(stringResource(R.string.jmp_catalog), stringResource(R.string.jmp_catalog_sub), null,
        enabled = !busy && source != null && disc != null && disc.titleId != 0L) { catalog = true }
      ActionItem(stringResource(R.string.jmp_import), stringResource(R.string.jmp_summary), null,
        enabled = !busy && source != null && disc != null && disc.titleId != 0L) { importingPatch = true }
      ActionItem(stringResource(R.string.jmp_hub), "jayxbox.com", null, enabled = !busy) {
        val link = Uri.parse("https://jayxbox.com/Retail-Game-Modification/PatchHub.php")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, link)) }.onFailure {
          scope.launch { snackbar.showSnackbar(link.toString()) }
        }
      }
      ActionItem(stringResource(R.string.game_mods_import), stringResource(R.string.game_mods_import_desc), null, enabled = !busy) {
        pickMod.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
      }
      ActionItem(stringResource(R.string.game_cheats_import), stringResource(R.string.game_cheats_import_desc), null, enabled = !busy) {
        pickCheats.launch(arrayOf("text/plain", "application/octet-stream"))
      }
      ActionItem(stringResource(R.string.mods_add), stringResource(R.string.mods_add_summary), null, enabled = !busy) {
        addingMod = true
      }
      ActionItem(stringResource(R.string.cheat_enter_code), null, null, enabled = !busy) {
        editingCheat = true
      }
      if (current.hasUserContent) {
        ActionItem(stringResource(R.string.game_mods_remove), null, null, enabled = !busy) { remove = true }
      }
      if (hints.isNotEmpty()) {
        Section(stringResource(R.string.cheat_game_hints))
        hints.forEachIndexed { index, (label, _) ->
          ActionItem(label, null, null) { shownHint = index }
        }
      }
      if (game.isEmpty && hints.isEmpty()) {
        EmptyText(stringResource(R.string.mods_none))
      }
      if (game.mods.isNotEmpty()) {
        Section(stringResource(R.string.mods_section_mods))
        Hint(stringResource(R.string.mods_mods_desc))
        if (current.conflicts.isNotEmpty()) {
          ActionItem(stringResource(R.string.mods_conflicts_title),
            stringResource(R.string.mods_conflicts_open), null, enabled = !busy) { showConflicts = true }
        }
        for (mod in game.mods) {
          val by = if (mod.author.isNotEmpty()) stringResource(R.string.mods_by, mod.author) else ""
          SwitchItem(
            title = mod.name,
            summary = listOf(mod.description, by).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null },
            checked = mod.id in current.enabledMods,
            onChange = { vm.setMod(gameKey, mod.id, it) },
          )
          if (UserModPack.isJmp(mod.id)) {
            TextButton(enabled = !busy, onClick = { removeJmp = mod }) {
              Text(stringResource(R.string.jmp_remove))
            }
          }
        }
      }
      if (game.cheats.isNotEmpty()) {
        Section(stringResource(R.string.mods_section_cheats))
        Hint(stringResource(R.string.mods_cheats_desc))
        for (cheat in game.cheats) {
          if (cheat.once) {
            Hint(stringResource(R.string.cheat_once_in_pause, cheat.name))
            continue
          }
          SwitchItem(
            title = cheat.name,
            summary = cheat.note.ifEmpty { null },
            checked = cheats[cheat.name] == true,
            onChange = { v ->
              choices.setCheat(cheat.name, v)
              cheats[cheat.name] = v
            },
          )
        }
      }
    }
  }
  shownHint?.let(hints::getOrNull)?.let { (label, body) ->
    AlertDialog(onDismissRequest = { shownHint = null },
      title = { Text(label) }, text = { Text(body) },
      confirmButton = {
        TextButton(onClick = { shownHint = null }) { Text(stringResource(android.R.string.ok)) }
      })
  }
  if (addingMod && !busy) AlertDialog(
    onDismissRequest = { addingMod = false },
    title = { Text(stringResource(R.string.mods_add)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(gameKey)
        OutlinedTextField(modName, { modName = it }, label = {
          Text(stringResource(R.string.mods_add_name))
        }, singleLine = true)
        OutlinedTextField(modPatches, { modPatches = it }, label = {
          Text(stringResource(R.string.mods_add_patches))
        }, minLines = 6, maxLines = 12)
        Hint(stringResource(R.string.mods_add_help))
      }
    },
    confirmButton = {
      TextButton(onClick = {
        addingMod = false
        vm.addMod(gameKey, modName, modPatches)
        modName = ""
        modPatches = ""
      }, enabled = modPatches.isNotBlank()) {
        Text(stringResource(R.string.mods_add_save))
      }
    },
    dismissButton = {
      TextButton(onClick = { addingMod = false }) { Text(stringResource(android.R.string.cancel)) }
    },
  )
  if (editingCheat && !busy) AlertDialog(
    onDismissRequest = { editingCheat = false },
    title = { Text(stringResource(R.string.cheat_enter_code)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(gameKey)
        OutlinedTextField(cheatName, { cheatName = it }, label = {
          Text(stringResource(R.string.cheat_rule_name))
        }, singleLine = true)
        OutlinedTextField(cheatCode, { cheatCode = it }, label = {
          Text(stringResource(R.string.cheat_rule_code))
        }, minLines = 3, maxLines = 8)
        SwitchItem(stringResource(R.string.cheat_rule_once), null, oneShot) { oneShot = it }
      }
    },
    confirmButton = {
      TextButton(onClick = {
        editingCheat = false
        vm.addCheat(gameKey, cheatName, cheatCode, oneShot)
      }, enabled = cheatName.isNotBlank() && cheatCode.isNotBlank()) {
        Text(stringResource(android.R.string.ok))
      }
    },
    dismissButton = {
      TextButton(onClick = { editingCheat = false }) { Text(stringResource(android.R.string.cancel)) }
    },
  )
  pending?.let { uri ->
    ConfirmDialog(title = stringResource(if (importingCheats) R.string.game_cheats_import else R.string.game_mods_import),
      text = stringResource(R.string.game_mods_confirm, title, gameKey), confirm = stringResource(R.string.hdd_saves_import_go),
      onConfirm = { pending = null; vm.install(gameKey, Uri.parse(uri), importingCheats) }, onDismiss = { pending = null })
  }
  removeJmp?.let { mod ->
    ConfirmDialog(title = stringResource(R.string.jmp_remove), text = mod.name,
      confirm = stringResource(R.string.common_delete), onConfirm = { removeJmp = null; vm.removeJmp(gameKey, mod.id) },
      onDismiss = { removeJmp = null })
  }
  if (remove) ConfirmDialog(title = stringResource(R.string.game_mods_remove), text = stringResource(R.string.game_mods_remove_desc),
    confirm = stringResource(R.string.common_delete), onConfirm = { remove = false; vm.removeUserContent(gameKey) }, onDismiss = { remove = false })
  if (busy) AlertDialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    title = { Text(stringResource(R.string.game_mods_working)) }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})

}
