package com.rfandango.haku_x.online

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.compose.material3.AlertDialog as ComposeDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import com.rfandango.haku_x.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun RoomDiagnosticsDialog(data: RoomDiagnostics, onDismiss: () -> Unit) {
  val context = LocalContext.current
  var detailed by remember { mutableStateOf(false) }
  ComposeDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.online_diagnostics_title)) },
    text = { Text(description(context, data, detailed)) },
    confirmButton = {
      TextButton(onClick = { if (detailed) share(context, data) else detailed = true }) {
        Text(stringResource(if (detailed) R.string.online_diagnostics_export else R.string.online_diagnostics_details))
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
  )
}

internal fun showGameDiagnostics(activity: Activity, directory: File, launchAt: Long): AlertDialog {
  val scope = CoroutineScope(Dispatchers.Main)
  var detailed = false
  var data = RoomDiagnostics(RoomHealth.CONNECTING)
  val content = TextView(activity).apply {
    val padding = (24 * resources.displayMetrics.density).toInt()
    setPadding(padding, padding, padding, padding)
    textSize = 16f
  }
  val view = ScrollView(activity).apply { addView(content) }
  val dialog = AlertDialog.Builder(activity)
    .setTitle(R.string.online_diagnostics_title)
    .setView(view)
    .setNegativeButton(android.R.string.cancel, null)
    .setPositiveButton(R.string.online_diagnostics_details, null)
    .create()
  fun render() {
    val text = description(activity, data, detailed)
    if (content.text.toString() != text) content.text = text
  }
  dialog.setOnDismissListener { scope.cancel() }
  dialog.setOnKeyListener { _, key, event ->
    when (key) {
      KeyEvent.KEYCODE_BUTTON_A -> {
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
          dialog.currentFocus?.takeIf(View::isClickable)?.performClick()
        }
        true
      }
      KeyEvent.KEYCODE_BUTTON_B -> {
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.dismiss()
        true
      }
      else -> false
    }
  }
  dialog.show()
  val action = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
  action.setOnClickListener {
    if (detailed) {
      share(activity, data)
    } else {
      detailed = true
      action.setText(R.string.online_diagnostics_export)
      render()
    }
  }
  action.requestFocus()
  render()
  scope.launch {
    while (isActive) {
      data = withContext(Dispatchers.IO) { RoomDiagnostics.read(directory, launchAt, SystemClock::elapsedRealtime) }
      render()
      delay(1_000)
    }
  }
  return dialog
}

private fun description(context: Context, data: RoomDiagnostics, detailed: Boolean): String = with(context) {
  val (title, next) = when (data.health) {
    RoomHealth.CONNECTING -> R.string.online_diagnostics_connecting to R.string.online_diagnostics_wait
    RoomHealth.READY -> R.string.online_diagnostics_ready to R.string.online_diagnostics_ready_hint
    RoomHealth.UNSTABLE -> R.string.online_diagnostics_unstable to R.string.online_diagnostics_unstable_hint
    RoomHealth.RECOVERING -> R.string.online_diagnostics_recovering to R.string.online_diagnostics_recovering_hint
    RoomHealth.FAILED -> R.string.online_diagnostics_failed to R.string.online_diagnostics_restart
    RoomHealth.ENDED -> R.string.online_room_membership_ended to R.string.online_diagnostics_new_invite
    RoomHealth.GAME_SESSION_ENDED -> R.string.online_diagnostics_session_ended to R.string.online_diagnostics_session_hint
    RoomHealth.IDENTITY_CONFLICT -> R.string.online_diagnostics_identity_conflict to R.string.online_diagnostics_restart
    RoomHealth.WAITING_FOR_PLAYER -> R.string.online_room_waiting to R.string.online_diagnostics_before_game
    RoomHealth.BEFORE_GAME -> R.string.online_diagnostics_before_game to R.string.online_diagnostics_start_game
    RoomHealth.ROOM_SERVICE_UNAVAILABLE -> R.string.online_room_recovering to R.string.online_error_network
    RoomHealth.ROOM_ACTION_FAILED -> R.string.online_diagnostics_room_action_failed to R.string.online_diagnostics_retry
    RoomHealth.METRICS_UNAVAILABLE -> R.string.online_diagnostics_no_metrics to R.string.online_diagnostics_restart
    RoomHealth.INVITATION_UNAVAILABLE -> R.string.online_diagnostics_invite_unavailable to R.string.online_diagnostics_new_invite
    RoomHealth.GAME_INCOMPATIBLE -> R.string.online_diagnostics_game_incompatible to R.string.online_diagnostics_game_hint
    RoomHealth.ROOM_UNAVAILABLE -> R.string.online_diagnostics_room_unavailable to R.string.online_diagnostics_room_hint
    RoomHealth.RATE_LIMITED -> R.string.online_diagnostics_room_action_failed to R.string.online_error_rate_limited
  }
  buildString {
    append(getString(title))
    append("\n\n")
    append(getString(next))
    if (!detailed) return@buildString
    append("\n\n")
    val route = when (data.route) {
      GameRoute.DIRECT -> R.string.online_diagnostics_route_direct
      GameRoute.RELAY -> R.string.online_diagnostics_route_relay
      null -> R.string.online_diagnostics_route_unavailable
    }
    appendLine(getString(route))
    val path = data.path
    if (data.route != null && path != null && path.measured > 0) {
      appendLine(getString(R.string.online_diagnostics_loss, path.lost, path.measured))
      if (path.medianMs != null && path.p95Ms != null) {
        appendLine(getString(R.string.online_diagnostics_rtt, path.medianMs, path.p95Ms))
      }
      path.jitterMs?.let { appendLine(getString(R.string.online_diagnostics_jitter, it)) }
    } else {
      appendLine(getString(R.string.online_diagnostics_no_probes))
    }
    path?.let { appendLine(getString(R.string.online_diagnostics_frames, it.framesSent, it.framesReceived)) }
    append("\n")
    append(getString(R.string.online_diagnostics_privacy))
  }
}

private fun share(context: Context, data: RoomDiagnostics) {
  runCatching {
    val directory = File(context.cacheDir, "connection-reports")
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) error("Report directory")
    val cutoff = System.currentTimeMillis() - 3_600_000L
    directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    val report = File.createTempFile("BoxForever-connection-", ".txt", directory)
    report.writeText(data.report(), Charsets.US_ASCII)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".game-media", report)
    val intent = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_STREAM, uri)
      clipData = ClipData.newRawUri("BoxForever System Link diagnostics", uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.online_diagnostics_export)))
  }.onFailure {
    Toast.makeText(context, R.string.online_diagnostics_export_failed, Toast.LENGTH_LONG).show()
  }
}
