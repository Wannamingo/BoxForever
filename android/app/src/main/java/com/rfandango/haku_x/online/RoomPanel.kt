package com.rfandango.haku_x.online

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.Game
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class RoomPanelRequest(val game: Game? = null, val token: String? = null)

@Composable
internal fun RoomPanel(
  request: RoomPanelRequest, membership: RoomMembership, voice: RoomVoice?, candidates: List<Game>, onDismiss: () -> Unit,
  launch: (Game, RoomRun) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val client = remember { RoomClient(context) }
  val status by membership.state.collectAsStateWithLifecycle()
  var review by remember(request) { mutableStateOf<Pair<JSONObject, RoomInvite>?>(null) }
  var selected by remember(request) { mutableStateOf(request.game) }
  var code by remember(request) { mutableStateOf("") }
  var busy by remember(request) { mutableStateOf(true) }
  var failure by remember(request) { mutableStateOf<String?>(null) }

  suspend fun <T> io(block: suspend () -> T): T? {
    return try {
      withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: RoomFailure) {
      failure = e.code
      null
    } catch (_: Exception) {
      failure = "unavailable"
      null
    }
  }

  fun act(action: suspend () -> Unit) {
    if (busy) return
    busy = true
    failure = null
    scope.launch {
      try {
        action()
      } finally {
        busy = false
      }
    }
  }

  fun compatibleGame(): Pair<Game, JSONObject> {
    val games = listOfNotNull(selected) + candidates.filter { it.uri != selected?.uri }
    var reason = "missing_game"
    for (game in games) {
      try {
        return game to RoomRun.probe(context, game)
      } catch (e: RoomFailure) {
        if (reason == "missing_game" || reason == "incompatible_edition") reason = e.code
      }
    }
    throw RoomFailure(reason)
  }

  LaunchedEffect(request) {
    val token = request.token
    if (token != null) {
      review = io { val key = RoomClient.token(token); key to client.preview(key) }
    }
    busy = false
  }

  val room = status.room
  val loading = busy || status.connection == RoomConnection.CHECKING
  val invite = review
  val link = room?.link
  val shareText = link?.let { stringResource(R.string.online_room_share_text, it.url, it.code) }
  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    title = { Text(stringResource(if (invite == null) R.string.online_room_title else R.string.online_room_invitation)) },
    text = {
      Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
        if (loading) CircularProgressIndicator()
        failure?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
        when (status.connection) {
          RoomConnection.RECOVERING -> Text(stringResource(R.string.online_room_recovering))
          RoomConnection.ENDED -> Text(stringResource(R.string.online_room_membership_ended))
          else -> Unit
        }
        when {
          invite != null -> Text(stringResource(R.string.online_room_invited, invite.second.owner, invite.second.title))
          room != null -> {
            Text(stringResource(R.string.online_room_players, room.names.size, room.names.joinToString(", ")))
            if (link != null) {
              Text(stringResource(R.string.online_room_code_value, link.code))
              TextButton(enabled = !busy, onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                  .setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText), null))
              }) { Text(stringResource(R.string.online_room_share)) }
              TextButton(enabled = !busy, onClick = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("BoxForever", link.code))
              }) { Text(stringResource(R.string.online_room_copy)) }
              TextButton(enabled = !busy, onClick = { act { io { membership.change { client.rotate(room.id) } } } }) {
                Text(stringResource(R.string.online_room_new_invite))
              }
            }
            Text(stringResource(if (room.names.size < 2) R.string.online_room_waiting else R.string.online_room_match_hint))
            voice?.let { RoomVoiceControls(it) }
            TextButton(enabled = !busy, onClick = { act {
              io {
                membership.change {
                  try {
                    client.leave(room.id)
                  } catch (e: RoomFailure) {
                    if (e.code != "session_expired" && e.code != "membership_inactive") throw e
                  }
                  null
                }
              }
            } }) { Text(stringResource(R.string.online_room_leave)) }
          }
          else -> {
            if (request.game != null) TextButton(enabled = !loading, onClick = {
              act { io {
                val build = RoomRun.probe(context, request.game)
                membership.change { client.create(build) }
              } }
            }) { Text(stringResource(R.string.online_room_create)) }
            OutlinedTextField(code, { if (it.length <= 9) code = it },
              label = { Text(stringResource(R.string.online_room_code)) }, singleLine = true,
              enabled = !busy, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = !busy && code.isNotBlank(), onClick = { act {
              review = io { val key = RoomClient.code(code); key to client.preview(key) }
            } }) { Text(stringResource(R.string.online_room_find_invite)) }
          }
        }
      }
    },
    confirmButton = {
      when {
        invite != null -> TextButton(enabled = !busy, onClick = { act {
          io {
            if (RoomRun.hasRunningGame(context)) throw RoomFailure("game_running")
            val (game, build) = compatibleGame()
            membership.change { client.join(invite.first, build) }
            game
          }?.let { game -> selected = game; review = null }
        } }) { Text(stringResource(R.string.online_room_join)) }
        room != null -> TextButton(
          enabled = !busy && status.connection == RoomConnection.READY && room.names.size == 2, onClick = { act {
          io {
            val (game, build) = compatibleGame()
            game to RoomRun.stage(context, build, membership, room.id)
          }?.let { (game, run) -> onDismiss(); launch(game, run) }
        } }) { Text(stringResource(R.string.online_room_play)) }
      }
    },
    dismissButton = {
      TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
    },
  )
}

private fun roomError(code: String): Int = when (code) {
  "invalid_invite", "invite_not_found" -> R.string.online_error_invite
  "invite_expired", "invite_revoked" -> R.string.online_error_expired
  "room_full" -> R.string.online_error_full
  "missing_game", "local_disc_required" -> R.string.online_error_missing
  "incompatible_edition", "unsupported_profile" -> R.string.online_error_edition
  "incompatible_title_update" -> R.string.online_error_tu
  "incompatible_mods" -> R.string.online_error_mods
  "already_in_other_room" -> R.string.online_error_other_room
  "membership_inactive", "waiting_for_peer", "stale_generation" -> R.string.online_error_peer
  "game_running" -> R.string.online_error_running
  else -> R.string.online_error_network
}
