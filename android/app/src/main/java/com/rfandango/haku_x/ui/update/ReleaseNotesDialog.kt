package com.rfandango.haku_x.ui.update

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.common.ActionItem

internal fun releaseNotesFor(version: Int): Int? = when (version) {
  53 -> R.array.release_300_changes
  54 -> R.array.release_310_changes
  55 -> R.array.release_311_changes
  56 -> R.array.release_312_changes
  57 -> R.array.release_313_changes
  58 -> R.array.release_314_changes
  59 -> R.array.release_315_changes
  60 -> R.array.release_316_changes
  61 -> R.array.release_317_changes
  62 -> R.array.release_318_changes
  63 -> R.array.release_319_changes
  else -> null
}

internal fun shouldShowReleaseNotes(version: Int, previousVersion: Int, updatedInPlace: Boolean): Boolean =
  version > previousVersion && (previousVersion > 0 || updatedInPlace)

@Suppress("DEPRECATION") // PackageInfo's legacy flags overload supports Android 9.
internal fun updatedInPlace(context: Context): Boolean =
  runCatching {
    val install = context.packageManager.getPackageInfo(context.packageName, 0)
    install.lastUpdateTime > install.firstInstallTime
  }.getOrDefault(false)

@Composable
internal fun ReleaseNotesDialog(changes: Int, onDismiss: () -> Unit) {
  var support by rememberSaveable { mutableStateOf(false) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(if (support) stringResource(R.string.settings_support_title)
        else stringResource(R.string.release_notes_title, BuildConfig.VERSION_NAME))
    },
    text = {
      Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (support) ProjectSupportActions()
        else {
          for (change in stringArrayResource(changes)) Text("• $change")
          Text(stringResource(R.string.release_notes_support))
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { if (support) onDismiss() else support = true }) {
        Text(stringResource(if (support) android.R.string.ok else R.string.release_notes_support_action))
      }
    },
    dismissButton = if (support) null else ({
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.release_notes_continue)) }
    }),
  )
}

@Composable
internal fun ProjectSupportActions() {
  val context = LocalContext.current
  val links = LocalUriHandler.current
  fun open(uri: String) {
    if (runCatching { links.openUri(uri) }.isFailure)
      Toast.makeText(context, R.string.settings_support_link_error, Toast.LENGTH_SHORT).show()
  }
  ActionItem("PayPal", stringResource(R.string.settings_support_international), null) {
    open("https://paypal.me/BoxForever")
  }
  ActionItem(stringResource(R.string.settings_support_sbp), stringResource(R.string.settings_support_russia), null) {
    open("https://godonate.ru/@boxforever")
  }
}
