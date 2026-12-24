package com.rfandango.haku_x.online

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FriendsPanel(
  client: RoomClient,
  room: OnlineRoom?,
  onClose: () -> Unit,
  onRestore: (suspend (String) -> FriendsState)?,
  onJoin: suspend (FriendInvitation, String?) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var state by remember { mutableStateOf<FriendsState?>(null) }
  var enrolled by remember { mutableStateOf(client.friendsEnrolled) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var code by remember { mutableStateOf("") }
  var sentTo by remember(room?.id) { mutableStateOf<String?>(null) }
  var passwordInvite by remember { mutableStateOf<FriendInvitation?>(null) }
  var password by remember(passwordInvite) { mutableStateOf("") }
  var removing by remember { mutableStateOf<FriendEntry?>(null) }
  var recoveryDialog by remember { mutableStateOf(false) }
  var recoveryKey by remember(recoveryDialog) { mutableStateOf("") }

  fun perform(block: suspend () -> Unit) {
    if (busy) return
    busy = true
    error = null
    scope.launch {
      try {
        block()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        error = (failure as? RoomFailure)?.code ?: "unavailable"
      } finally {
        busy = false
      }
    }
  }

  LaunchedEffect(enrolled, busy) {
    if (!enrolled || busy) return@LaunchedEffect
    if (state != null) delay(20_000)
    while (true) {
      try {
        state = withContext(Dispatchers.IO) { client.friendsState() }
        if (error == "unavailable") error = null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        error = (failure as? RoomFailure)?.code ?: "unavailable"
      }
      delay(20_000)
    }
  }

  fun join(invite: FriendInvitation, key: String?) {
    perform {
      onJoin(invite, key)
      onClose()
    }
  }

  val current = state
  val canInvite = room != null && room.isOwner && room.members.size < room.capacity
  AlertDialog(
    onDismissRequest = { if (!busy) onClose() },
    title = { Text(stringResource(R.string.online_friends)) },
    text = {
      Column(Modifier.fillMaxWidth()) {
        error?.takeIf { passwordInvite == null && removing == null && !recoveryDialog }?.let {
          Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error)
        }
        when {
          !enrolled -> {
            Text(stringResource(R.string.online_friends_enroll_hint))
            TextButton(enabled = !busy, onClick = { perform {
              state = withContext(Dispatchers.IO) { client.enrollFriends() }
              enrolled = true
            } }) { Text(stringResource(R.string.online_friends_enroll)) }
            if (onRestore != null) TextButton(enabled = !busy, onClick = {
              error = null
              recoveryDialog = true
            }) { Text(stringResource(R.string.online_friends_restore)) }
          }
          current == null -> {
            if (error == null) Text(stringResource(R.string.online_friends_loading))
            else TextButton(enabled = !busy, onClick = { perform {
              state = withContext(Dispatchers.IO) { client.friendsState() }
            } }) { Text(stringResource(R.string.online_catalog_refresh)) }
          }
          else -> LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
              Text(current.name, style = MaterialTheme.typography.titleSmall)
              Text(stringResource(R.string.online_friends_code, current.code))
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = {
                  context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("BoxForever", current.code))
                }) { Text(stringResource(R.string.online_friends_copy_code)) }
                TextButton(enabled = !busy, onClick = { perform {
                  state = withContext(Dispatchers.IO) { client.friendsState(!current.showPresence) }
                } }) {
                  Text(stringResource(if (current.showPresence) R.string.online_friends_hide_presence
                    else R.string.online_friends_show_presence))
                }
              }
              TextButton(enabled = !busy, onClick = { error = null; recoveryDialog = true }) {
                Text(stringResource(R.string.online_friends_recovery))
              }
              OutlinedTextField(code, { code = it.take(24) },
                label = { Text(stringResource(R.string.online_friends_enter_code)) },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
              TextButton(enabled = !busy && code.isNotBlank(), onClick = { perform {
                state = withContext(Dispatchers.IO) { client.requestFriend(code) }
                code = ""
              } }) { Text(stringResource(R.string.online_friends_request)) }
              if (current.players.isEmpty() && current.invites.isEmpty()) Text(stringResource(R.string.online_friends_empty))
            }
            items(current.invites, key = { "invite-" + it.id }) { invite ->
              HorizontalDivider()
              Text(stringResource(R.string.online_room_invited, invite.sender, invite.profile.title))
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = !busy && room == null, onClick = {
                  if (invite.requiresPassword) {
                    error = null
                    passwordInvite = invite
                  } else join(invite, null)
                }) { Text(stringResource(R.string.online_room_join)) }
                TextButton(enabled = !busy, onClick = { perform {
                  state = withContext(Dispatchers.IO) { client.dismissFriendInvite(invite.id) }
                } }) { Text(stringResource(R.string.online_friends_decline)) }
              }
            }
            items(current.players, key = { it.id }) { friend ->
              HorizontalDivider()
              Text(friend.name, style = MaterialTheme.typography.titleSmall)
              Text(stringResource(when (friend.relation) {
                "incoming" -> R.string.online_friends_request_incoming
                "outgoing" -> R.string.online_friends_request_outgoing
                else -> when (friend.presence) {
                  "online" -> R.string.online_friends_status_online
                  "in_room" -> R.string.online_friends_status_in_room
                  else -> R.string.online_friends_status_offline
                }
              }), style = MaterialTheme.typography.bodySmall)
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (friend.relation == "incoming") TextButton(enabled = !busy, onClick = { perform {
                  state = withContext(Dispatchers.IO) { client.setFriend(friend.id, true) }
                } }) { Text(stringResource(R.string.online_friends_accept)) }
                if (canInvite && room != null && friend.relation == "friend" && room.members.none { it.id == friend.id }) {
                  TextButton(enabled = !busy, onClick = { perform {
                    withContext(Dispatchers.IO) { client.inviteFriend(friend.id, room.id) }
                    sentTo = friend.id
                  } }) { Text(stringResource(R.string.online_friends_invite)) }
                }
                TextButton(enabled = !busy, onClick = {
                  if (friend.relation == "friend") removing = friend
                  else perform { state = withContext(Dispatchers.IO) { client.setFriend(friend.id, false) } }
                }) { Text(stringResource(when (friend.relation) {
                  "incoming" -> R.string.online_friends_decline
                  "outgoing" -> R.string.online_friends_cancel_request
                  else -> R.string.online_friends_remove
                })) }
              }
              if (sentTo == friend.id) Text(stringResource(R.string.online_friends_sent),
                modifier = Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall)
            }
          }
        }
      }
    },
    confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } },
  )

  if (recoveryDialog) {
    fun closeRecovery() { if (!busy) { recoveryDialog = false; error = null } }
    AlertDialog(
      onDismissRequest = ::closeRecovery,
      title = { Text(stringResource(if (enrolled) R.string.online_friends_recovery else R.string.online_friends_restore)) },
      text = {
        Column {
          if (enrolled) {
            Text(stringResource(R.string.online_friends_recovery_hint))
            if (recoveryKey.isNotEmpty()) {
              TextButton(onClick = {
                val clip = ClipData.newPlainText("BoxForever", recoveryKey)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
              }) { Text(stringResource(R.string.online_friends_recovery_copy)) }
            }
          } else {
            Text(stringResource(R.string.online_friends_restore_hint))
            RoomPasswordField(recoveryKey, !busy, optional = false, label = R.string.online_friends_recovery) { recoveryKey = it }
          }
          error?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
        }
      },
      confirmButton = {
        if (enrolled && recoveryKey.isEmpty()) TextButton(enabled = !busy, onClick = { perform {
          recoveryKey = withContext(Dispatchers.IO) { client.createRecoveryKey() }
        } }) { Text(stringResource(R.string.online_friends_recovery_generate)) }
        else if (!enrolled && onRestore != null) TextButton(enabled = !busy && recoveryKey.isNotBlank(), onClick = { perform {
          state = onRestore(recoveryKey)
          enrolled = true
          recoveryDialog = false
        } }) { Text(stringResource(R.string.online_friends_restore)) }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = ::closeRecovery) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  passwordInvite?.let { invite ->
    fun closePassword() { if (!busy) { passwordInvite = null; error = null } }
    AlertDialog(
      onDismissRequest = ::closePassword,
      title = { Text(invite.profile.title) },
      text = {
        Column {
          RoomPasswordField(password, !busy, optional = false) { password = it }
          error?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
        }
      },
      confirmButton = {
        TextButton(enabled = !busy && password.isNotBlank(), onClick = { join(invite, password) }) {
          Text(stringResource(R.string.online_room_join))
        }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = ::closePassword) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  removing?.let { target ->
    fun closeRemove() { if (!busy) { removing = null; error = null } }
    AlertDialog(
      onDismissRequest = ::closeRemove,
      title = { Text(stringResource(R.string.online_friends_remove_title, target.name)) },
      text = { error?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) } },
      confirmButton = {
        TextButton(enabled = !busy, onClick = { perform {
          state = withContext(Dispatchers.IO) { client.setFriend(target.id, false) }
          removing = null
        } }) { Text(stringResource(R.string.online_friends_remove)) }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = ::closeRemove) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
}
