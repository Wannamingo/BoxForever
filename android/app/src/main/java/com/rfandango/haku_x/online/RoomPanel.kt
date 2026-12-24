package com.rfandango.haku_x.online

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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

internal class RoomPanelRequest(val game: Game? = null, val token: String? = null, val titleId: Long? = null)

private enum class ModerationAction(val label: Int) {
  KICK(R.string.online_room_kick),
  BLOCK(R.string.online_room_block),
  REVOKE(R.string.online_room_revoke_invite),
}

private data class ModerationPrompt(val action: ModerationAction, val room: OnlineRoom, val target: RoomPlayer? = null)
private data class RoomNamePrompt(val room: OnlineRoom?, val initialName: String)

private sealed interface RoomCompatibility {
  data object Checking : RoomCompatibility
  data object Compatible : RoomCompatibility
  data class Issue(val code: String) : RoomCompatibility
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomPanel(
  request: RoomPanelRequest, membership: RoomMembership, voice: RoomVoice?, candidates: List<Game>,
  candidateTitleIds: Map<android.net.Uri, Long>, pendingFriends: Int, onDismiss: () -> Unit,
  launch: (Game, RoomRun) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val client = remember { RoomClient(context) }
  val status by membership.state.collectAsStateWithLifecycle()
  var review by remember(request) { mutableStateOf<Pair<JSONObject, RoomInvite>?>(null) }
  var selected by remember(request) { mutableStateOf(request.game) }
  var inviteInput by remember(request) { mutableStateOf("") }
  var busy by remember(request) { mutableStateOf(true) }
  var failure by remember(request) { mutableStateOf<String?>(null) }
  var options by remember(request) { mutableStateOf<RoomOptions?>(null) }
  var profileChoice by remember(request) { mutableStateOf<RoomProfile?>(null) }
  var tab by remember(request) { mutableStateOf(if (request.token == null) RoomHubTab.BROWSE else RoomHubTab.JOIN) }
  var query by remember(request) { mutableStateOf("") }
  var catalogRevision by remember(request) { mutableStateOf(0) }
  var language by remember(request) { mutableStateOf<String?>(null) }
  var voiceFilter by remember(request) { mutableStateOf<String?>(null) }
  var expectVoice by remember(request) { mutableStateOf(false) }
  var publicRoom by remember(request) { mutableStateOf(false) }
  var createLanguage by remember(request) { mutableStateOf<String?>(null) }
  var createName by remember(request) { mutableStateOf("") }
  var createDescription by remember(request) { mutableStateOf("") }
  var createCapacity by remember(request) { mutableStateOf<Int?>(null) }
  var friendsOpen by remember(request) { mutableStateOf(false) }
  var createRegion by remember(request) { mutableStateOf<String?>(null) }
  var createDiscord by remember(request) { mutableStateOf("") }
  var createPassword by remember(request) { mutableStateOf("") }
  var lockedRoom by remember(request) { mutableStateOf<CatalogRoom?>(null) }
  var blocked by remember(request) { mutableStateOf<List<RoomPlayer>?>(null) }
  var prompt by remember(request) { mutableStateOf<ModerationPrompt?>(null) }
  var diagnostics by remember(request) { mutableStateOf(false) }
  var inviteOptions by remember(request) { mutableStateOf(false) }
  var inviteQr by remember(request) { mutableStateOf<String?>(null) }
  var namePrompt by remember(request) { mutableStateOf<RoomNamePrompt?>(null) }
  var preflightRevision by remember(request) { mutableStateOf(0) }
  val catalogOptions = options?.catalog
  val roomDetails = options?.roomDetails == true
  val roomExtras = options?.roomExtras == true
  val profiles = options?.profiles.orEmpty().filter {
    val titleId = it.titleId
    titleId == request.titleId || candidates.any { game -> candidateTitleIds[game.uri] == titleId }
  }
  val gameProfile = profileChoice?.takeIf { it in profiles }
    ?: profiles.firstOrNull { it.titleId == request.titleId } ?: profiles.firstOrNull()
  var catalogBuild by remember(request, gameProfile, candidates, candidateTitleIds) { mutableStateOf<JSONObject?>(null) }
  var catalogPage by remember(request, gameProfile, language, voiceFilter, catalogRevision) {
    mutableStateOf<CatalogPage?>(null)
  }
  var catalogLoading by remember(request, gameProfile, language, voiceFilter, catalogRevision) { mutableStateOf(false) }
  var joinFailure by remember(request, gameProfile, language, voiceFilter, catalogRevision) {
    mutableStateOf<Pair<String, String>?>(null)
  }
  val defaultLanguage = context.resources.configuration.locales[0]?.language
    ?.takeIf { it in catalogLanguages } ?: "any"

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

  fun compatibleGame(profile: RoomProfile): Pair<Game, JSONObject> {
    val games = (listOfNotNull(selected) + candidates.filter { it.uri != selected?.uri })
      .filter { it == selected || candidateTitleIds[it.uri] == profile.titleId }
    var reason = "missing_game"
    for (game in games) {
      try {
        return game to RoomRun.probe(context, game, profile)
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
    if (token == null || review != null) options = io { client.options() }
    busy = false
  }

  val room = status.room
  var preflight by remember(request, room?.id) { mutableStateOf<RoomCompatibility>(RoomCompatibility.Checking) }
  LaunchedEffect(room?.id, selected?.uri, candidates, candidateTitleIds, preflightRevision) {
    if (room != null) {
      preflight = RoomCompatibility.Checking
      preflight = try {
        withContext(Dispatchers.IO) { compatibleGame(room.profile) }
        RoomCompatibility.Compatible
      } catch (e: CancellationException) {
        throw e
      } catch (e: RoomFailure) {
        RoomCompatibility.Issue(e.code)
      } catch (_: Exception) {
        RoomCompatibility.Issue("missing_game")
      }
    }
  }
  val invite = review
  var invitePassword by remember(invite) { mutableStateOf("") }
  var catalogPassword by remember(lockedRoom) { mutableStateOf("") }

  fun joinCatalog(entry: CatalogRoom, profile: RoomProfile, password: String? = null) {
    act {
      joinFailure = null
      val game = io {
        if (RoomRun.hasRunningGame(context)) throw RoomFailure("game_running")
        val (candidate, build) = compatibleGame(entry.profile ?: profile)
        membership.change { client.joinPublic(entry.id, build, password) }
        candidate
      }
      if (game != null) {
        selected = game
        lockedRoom = null
      } else if (lockedRoom == null) {
        failure?.let { joinFailure = entry.id to it; failure = null }
      }
    }
  }
  val blockedPage = blocked
  val inHub = room == null && invite == null && blockedPage == null
  val browse = inHub && tab == RoomHubTab.BROWSE && catalogOptions != null && gameProfile != null
  LaunchedEffect(browse, gameProfile, candidates, candidateTitleIds, language, voiceFilter, catalogRevision, roomDetails, roomExtras) {
    val profile = gameProfile ?: return@LaunchedEffect
    if (!browse) return@LaunchedEffect
    catalogLoading = true
    try {
      catalogPage = io {
        val build = catalogBuild ?: compatibleGame(profile).second
        client.catalog(build, language, voiceFilter, includeUnavailable = roomDetails, roomExtras = roomExtras) to build
      }?.let { (page, build) -> catalogBuild = build; page }
    } finally {
      catalogLoading = false
    }
  }
  val loading = busy || status.connection == RoomConnection.CHECKING
  val canModerate = options?.moderation == true || room?.selfId != null
  val canEdit = options?.roomSettings == true
  val canChangeRoom = !busy && status.connection == RoomConnection.READY
  val link = room?.link
  val owner = room?.members?.firstOrNull { it.id == room.ownerId }
  val shareText = if (link != null && owner != null) {
    stringResource(R.string.online_room_share_text, owner.name, room.gameTitle, link.url, link.code)
  } else null
  fun back() {
    when {
      blocked != null -> { blocked = null; failure = null }
      invite != null && request.token == null -> { review = null; failure = null }
      else -> onDismiss()
    }
  }
  fun pickProfile(profile: RoomProfile) {
    profileChoice = profile
    failure = null
  }
  AlertDialog(
    onDismissRequest = { if (!busy) back() },
    title = {
      Column {
        Text(when {
          blockedPage != null -> stringResource(R.string.online_room_blocked_players)
          invite != null -> stringResource(R.string.online_room_invitation)
          room != null && owner != null -> room.customName ?: stringResource(R.string.online_room_named_after, owner.name)
          else -> stringResource(R.string.online_hub_title)
        })
        val openFriends = { friendsOpen = true }
        if (inHub) RoomHubTabs(tab, !busy, openFriends.takeIf { options?.friends == true }, pendingFriends) {
          tab = it
          failure = null
        }
      }
    },
    text = {
      val scroll = remember(tab, inHub) { androidx.compose.foundation.ScrollState(0) }
      Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(scroll)) {
        if (loading || (browse && catalogLoading)) CircularProgressIndicator()
        failure?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
        when (status.connection) {
          RoomConnection.RECOVERING -> Text(stringResource(R.string.online_room_recovering))
          RoomConnection.ENDED -> Text(stringResource(R.string.online_room_membership_ended))
          else -> Unit
        }
        when {
          blockedPage != null -> BlockedPlayersContent(blockedPage, !busy) { target ->
            act {
              io { client.unblock(target) }?.let { blocked = blockedPage.filterNot { it.id == target.id } }
            }
          }
          invite != null -> {
            Text(stringResource(R.string.online_room_invited, invite.second.owner, invite.second.title))
            if (invite.second.requiresPassword) RoomPasswordField(invitePassword, !busy, optional = false) {
              invitePassword = it
            }
          }
          room != null -> {
            if (room.listed) Text(stringResource(R.string.online_catalog_listed))
            Text(room.gameTitle, style = MaterialTheme.typography.titleMedium)
            room.description?.let { Text(it) }
            RoomSocialDetails(room.region, room.discord, !busy)
            Text(stringResource(if (room.profile.xboxLive) R.string.online_mode_xbox_live else R.string.online_mode_system_link))
            Text(stringResource(R.string.online_room_players, room.members.size, room.capacity))
            room.members.forEach { member ->
              val playerStatus = if (member.id in room.readyPlayers.orEmpty()) R.string.online_room_ready
                else R.string.online_room_not_ready
              Text(if (room.readyPlayers == null) member.name
                else stringResource(R.string.online_room_player_status, member.name, stringResource(playerStatus)))
            }
            val compatibility = preflight
            Text(stringResource(when (compatibility) {
              RoomCompatibility.Checking -> R.string.online_room_preflight_checking
              RoomCompatibility.Compatible -> R.string.online_room_preflight_compatible
              is RoomCompatibility.Issue -> roomError(compatibility.code)
            }))
            if (compatibility is RoomCompatibility.Issue) TextButton(enabled = !busy, onClick = {
              preflightRevision++
            }) { Text(stringResource(R.string.online_room_preflight_retry)) }
            if (link != null && shareText != null) {
              TextButton(enabled = !busy, onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                  .setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText), null))
              }) { Text(stringResource(R.string.online_room_share)) }
              TextButton(enabled = !busy, onClick = { inviteOptions = !inviteOptions }) {
                Text(stringResource(if (inviteOptions) R.string.online_room_hide_invite_options else R.string.online_room_invite_options))
              }
              if (inviteOptions) {
                Text(stringResource(R.string.online_room_code_value, link.code))
                TextButton(enabled = !busy, onClick = {
                  context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("BoxForever", link.url))
                }) { Text(stringResource(R.string.online_room_copy_link)) }
                TextButton(enabled = !busy, onClick = {
                  context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("BoxForever", link.code))
                }) { Text(stringResource(R.string.online_room_copy)) }
                TextButton(enabled = !busy, onClick = { inviteQr = link.url }) {
                  Text(stringResource(R.string.online_room_invite_qr))
                }
                TextButton(enabled = canChangeRoom, onClick = { act { io { membership.change { client.rotate(room.id) } } } }) {
                  Text(stringResource(R.string.online_room_new_invite))
                }
                if (canModerate) TextButton(enabled = canChangeRoom, onClick = {
                  prompt = ModerationPrompt(ModerationAction.REVOKE, room)
                }) { Text(stringResource(R.string.online_room_revoke_invite)) }
              }
            } else if (room.isOwner && link == null) {
              TextButton(enabled = canChangeRoom, onClick = { act { io { membership.change { client.rotate(room.id) } } } }) {
                Text(stringResource(R.string.online_room_issue_invite))
              }
            }
            if (room.selfId != null && room.readyPlayers != null) {
              val ready = room.selfId in room.readyPlayers
              TextButton(enabled = canChangeRoom && (ready || preflight == RoomCompatibility.Compatible), onClick = {
                act { io { membership.change { client.setReady(room.id, !ready) } } }
              }) {
                Text(stringResource(if (ready) R.string.online_room_clear_ready else R.string.online_room_set_ready))
              }
            }
            Text(stringResource(when {
              room.members.size < 2 -> R.string.online_room_waiting
              room.profile.xboxLive -> R.string.online_live_guide
              else -> R.string.online_room_match_hint
            }))
            voice?.let { RoomVoiceControls(it) }
            if (options?.friends == true) TextButton(enabled = !busy, onClick = { friendsOpen = true }) {
              Text(if (pendingFriends > 0) stringResource(R.string.online_friends_pending, pendingFriends)
                else stringResource(R.string.online_friends))
            }
            if (room.isOwner && canEdit) TextButton(enabled = canChangeRoom, onClick = {
              namePrompt = RoomNamePrompt(room, room.customName.orEmpty())
            }) { Text(stringResource(R.string.online_room_settings)) }
            if (room.listed && room.isOwner && !canEdit) TextButton(enabled = !busy, onClick = {
              act { io { membership.change { client.unlist(room.id) } } }
            }) { Text(stringResource(R.string.online_catalog_unlist)) }
            if (room.selfId != null) room.members.filterNot { it.id == room.selfId }.forEach { member ->
              if (room.isOwner) TextButton(enabled = canChangeRoom, onClick = {
                prompt = ModerationPrompt(ModerationAction.KICK, room, member)
              }) { Text(stringResource(R.string.online_room_kick_player, member.name)) }
              TextButton(enabled = canChangeRoom, onClick = {
                prompt = ModerationPrompt(ModerationAction.BLOCK, room, member)
              }) { Text(stringResource(R.string.online_room_block_player, member.name)) }
            }
          }
          tab == RoomHubTab.JOIN -> {
            OutlinedTextField(inviteInput, { inviteInput = it.take(256) },
              label = { Text(stringResource(R.string.online_hub_invite)) }, singleLine = true,
              enabled = !busy, modifier = Modifier.fillMaxWidth())
            Button(enabled = !busy && inviteInput.isNotBlank(), onClick = { act {
              review = io {
                val token = RoomInviteLinks.token(inviteInput.trim(), RoomClient.origin)
                val key = token?.let { RoomClient.token(it) } ?: RoomClient.code(inviteInput)
                key to client.preview(key)
              }
            } }) { Text(stringResource(R.string.online_room_find_invite)) }
          }
          options == null -> {
            if (!busy) TextButton(onClick = { act { options = io { client.options() } } }) {
              Text(stringResource(R.string.online_catalog_refresh))
            }
          }
          gameProfile == null -> Text(stringResource(R.string.online_hub_no_game))
          tab == RoomHubTab.BROWSE && catalogOptions != null -> {
            RoomHubProfilePicker(gameProfile, profiles, !loading, ::pickProfile)
            RoomCatalogContent(
              page = catalogPage, profile = gameProfile, query = query, enabled = !loading && !catalogLoading,
              language = language, voice = voiceFilter, voiceAvailable = catalogOptions.voiceAvailable,
              joinFailure = joinFailure,
              onQuery = { query = it },
              onLanguage = { value -> failure = null; language = value },
              onVoice = { value -> failure = null; voiceFilter = value },
              onRefresh = { failure = null; catalogRevision++ },
              onJoin = { entry ->
                if (entry.requiresPassword) {
                  failure = null
                  lockedRoom = entry
                } else joinCatalog(entry, gameProfile)
              },
            )
          }
          tab == RoomHubTab.BROWSE -> Text(stringResource(R.string.online_catalog_disabled))
          else -> {
            RoomHubProfilePicker(gameProfile, profiles, !loading, ::pickProfile)
            if (roomDetails) {
              OutlinedTextField(createName,
                { if (it.codePointCount(0, it.length) <= 32) createName = it },
                label = { Text(stringResource(R.string.online_hub_optional_name)) },
                enabled = !loading, singleLine = true, modifier = Modifier.fillMaxWidth())
              RoomDescriptionField(createDescription, !loading) { createDescription = it }
            } else {
              Text(stringResource(R.string.online_hub_metadata_unavailable),
                style = MaterialTheme.typography.bodySmall)
            }
            if (catalogOptions != null) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !publicRoom, onClick = { publicRoom = false }, enabled = !loading,
                  label = { Text(stringResource(R.string.online_hub_private)) })
                FilterChip(selected = publicRoom, onClick = { publicRoom = true }, enabled = !loading,
                  label = { Text(stringResource(R.string.online_hub_public)) })
              }
              if (publicRoom) {
                RoomLanguageFilter(createLanguage ?: defaultLanguage, !loading) { createLanguage = it ?: "any" }
                if (catalogOptions.voiceAvailable) FilterChip(selected = expectVoice, enabled = !loading,
                  onClick = { expectVoice = !expectVoice },
                  label = { Text(stringResource(R.string.online_catalog_voice_expected)) })
              }
            }
            val validDiscord = createDiscord.isBlank() || discordInvite.matches(createDiscord.trim())
            if (roomExtras) {
              RoomRegionPicker(createRegion, !loading) { createRegion = it }
              OutlinedTextField(createDiscord, { createDiscord = it.take(100) },
                label = { Text(stringResource(R.string.online_room_discord_field)) },
                enabled = !loading, singleLine = true, isError = !validDiscord, modifier = Modifier.fillMaxWidth())
              if (!validDiscord) Text(stringResource(R.string.online_error_room_discord), color = MaterialTheme.colorScheme.error)
              RoomPasswordField(createPassword, !loading, optional = true) { createPassword = it }
            }
            val capacityLimit = options?.takeIf { it.capacityOnCreate }?.maxCapacity ?: 2
            val capacity = (createCapacity ?: 2).coerceIn(2, capacityLimit)
            if (capacityLimit > 2) RoomCapacityPicker(capacity, capacityLimit, 2, !loading) { createCapacity = it }
            val listed = publicRoom && catalogOptions != null
            Button(enabled = !loading && validDiscord, onClick = { act {
              val details = RoomCreation(createName.takeIf { roomDetails }.orEmpty(),
                createDescription.takeIf { roomDetails }.orEmpty(), capacity.takeIf { capacityLimit > 2 },
                createRegion.takeIf { roomExtras }, createDiscord.trim().takeIf { roomExtras && it.isNotBlank() },
                createPassword.takeIf { roomExtras && it.isNotBlank() })
              io {
                val (game, build) = compatibleGame(gameProfile)
                membership.change {
                  if (listed) client.createPublic(build, createLanguage ?: defaultLanguage, expectVoice, details)
                  else client.create(build, details)
                }
                game
              }?.let {
                selected = it
                createName = ""
                createDescription = ""
                createCapacity = null
                createRegion = null
                createDiscord = ""
                createPassword = ""
              }
            } }) { Text(stringResource(if (listed) R.string.online_hub_create_public else R.string.online_room_create)) }
          }
        }
        if (blockedPage == null && invite == null && (!inHub || tab == RoomHubTab.JOIN) && canModerate) {
          TextButton(enabled = !loading, onClick = { act { blocked = io { client.blockedPlayers() } } }) {
            Text(stringResource(R.string.online_room_blocked_players))
          }
        }
        if (blockedPage == null && invite == null && (!inHub || tab == RoomHubTab.JOIN) && canEdit) {
          TextButton(enabled = !loading, onClick = { act {
            io { client.nickname() }?.let { namePrompt = RoomNamePrompt(null, it) }
          } }) { Text(stringResource(R.string.online_room_nickname)) }
        }
        if (blockedPage == null && (room != null || failure != null ||
            status.connection == RoomConnection.RECOVERING || status.connection == RoomConnection.ENDED)) {
          TextButton(enabled = !busy, onClick = { diagnostics = true }) {
            Text(stringResource(R.string.online_diagnostics_title))
          }
        }
      }
    },
    confirmButton = {
      when {
        blockedPage != null -> Unit
        invite != null -> TextButton(
          enabled = !busy && (!invite.second.requiresPassword || invitePassword.isNotBlank()), onClick = { act {
          io {
            if (RoomRun.hasRunningGame(context)) throw RoomFailure("game_running")
            val (game, build) = compatibleGame(invite.second.profile)
            membership.change { client.join(invite.first, build, invitePassword.takeIf { invite.second.requiresPassword }) }
            game
          }?.let { game -> selected = game; review = null }
        } }) { Text(stringResource(R.string.online_room_join)) }
        room != null -> TextButton(
          enabled = canChangeRoom && room.members.size >= 2 && preflight == RoomCompatibility.Compatible, onClick = { act {
          io {
            val (game, build) = compatibleGame(room.profile)
            game to RoomRun.stage(context, build, membership, room.id)
          }?.let { (game, run) -> onDismiss(); launch(game, run) } ?: run { preflightRevision++ }
        } }) { Text(stringResource(R.string.online_room_play)) }
      }
    },
    dismissButton = {
      if (room != null && invite == null && blockedPage == null) {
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
      TextButton(enabled = !busy, onClick = ::back) {
        Text(stringResource(if (blockedPage != null || (invite != null && request.token == null))
          R.string.online_catalog_back else android.R.string.cancel))
      }
    },
  )
  val restoreFriends: (suspend (String) -> FriendsState)? = if (room == null &&
    status.connection in setOf(RoomConnection.IDLE, RoomConnection.ENDED)) {
    { key ->
      membership.change { client.restoreFriends(key); client.current() }
      withContext(Dispatchers.IO) { client.friendsState() }
    }
  } else null
  if (friendsOpen) FriendsPanel(client, room, onClose = { friendsOpen = false }, onRestore = restoreFriends, onJoin = { invite, password ->
    selected = withContext(Dispatchers.IO) {
      if (RoomRun.hasRunningGame(context)) throw RoomFailure("game_running")
      val (game, build) = compatibleGame(invite.profile)
      membership.change { client.joinFriendInvite(invite.id, build, password) }
      game
    }
  })
  lockedRoom?.let { entry ->
    fun closePasswordDialog() {
      if (!busy) {
        lockedRoom = null
        failure = null
      }
    }
    AlertDialog(
      onDismissRequest = ::closePasswordDialog,
      title = { Text(entry.name) },
      text = {
        Column {
          RoomPasswordField(catalogPassword, !busy, optional = false) { catalogPassword = it }
          failure?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
        }
      },
      confirmButton = {
        TextButton(enabled = !busy && catalogPassword.isNotBlank() && gameProfile != null,
          onClick = { gameProfile?.let { joinCatalog(entry, it, catalogPassword) } }) {
          Text(stringResource(R.string.online_room_join))
        }
      },
      dismissButton = {
        TextButton(enabled = !busy, onClick = ::closePasswordDialog) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  inviteQr?.takeIf { it == link?.url }?.let { url -> RoomInviteQrDialog(url) { inviteQr = null } }
  if (diagnostics) {
    RoomDiagnosticsDialog(RoomDiagnostics.lobby(status.connection, room?.members?.size ?: 0, failure)) {
      diagnostics = false
    }
  }
  namePrompt?.let { edit ->
    RoomNameDialog(edit, catalogOptions != null, options?.maxCapacity ?: 2, roomDetails, busy, failure, onDismiss = {
      namePrompt = null
      failure = null
    }, onSave = { name, listed, capacity, description ->
      act {
        io {
          membership.change {
            if (edit.room != null) client.editRoom(edit.room.id, name, listed, capacity, description)
            else client.renamePlayer(name)
          }
          Unit
        }?.let { namePrompt = null }
      }
    })
  }
  prompt?.let { confirmation ->
    ConfirmModeration(confirmation, onDismiss = { prompt = null }, onConfirm = {
      prompt = null
      act {
        io {
          membership.change {
            val id = confirmation.room.id
            when (confirmation.action) {
              ModerationAction.REVOKE -> client.revokeInvite(id)
              ModerationAction.KICK -> client.kick(id, checkNotNull(confirmation.target))
              ModerationAction.BLOCK -> client.block(id, checkNotNull(confirmation.target))
            }
          }
        }
      }
    })
  }
}

@Composable
private fun RoomNameDialog(
  edit: RoomNamePrompt, catalogAvailable: Boolean, maxCapacity: Int, roomDetails: Boolean, busy: Boolean, failure: String?,
  onDismiss: () -> Unit, onSave: (String, Boolean?, Int?, String?) -> Unit,
) {
  var name by remember(edit) { mutableStateOf(edit.initialName) }
  var listed by remember(edit) { mutableStateOf(edit.room?.listed == true) }
  val room = edit.room
  var description by remember(edit) { mutableStateOf(room?.description.orEmpty()) }
  var capacity by remember(edit) { mutableStateOf(room?.capacity ?: 2) }
  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    title = { Text(stringResource(if (room == null) R.string.online_room_nickname else R.string.online_room_settings)) },
    text = {
      Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
        OutlinedTextField(
          value = name, onValueChange = { if (it.codePointCount(0, it.length) <= 32) name = it },
          label = { Text(stringResource(if (room == null) R.string.online_room_nickname else R.string.online_room_name)) },
          singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
        )
        if (room != null && roomDetails) RoomDescriptionField(description, !busy) { description = it }
        if (room != null && catalogAvailable) {
          Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.online_room_list_public), Modifier.weight(1f))
            Switch(checked = listed, onCheckedChange = { listed = it }, enabled = !busy)
          }
        }
        if (room != null && maxCapacity > 2) {
          RoomCapacityPicker(capacity, maxCapacity, room.members.size, !busy) { capacity = it }
        }
        failure?.let { Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error) }
      }
    },
    confirmButton = {
      TextButton(enabled = !busy && (room != null || name.isNotBlank()), onClick = {
        onSave(name.trim(), if (room != null && catalogAvailable) listed else null,
          if (room != null && maxCapacity > 2) capacity else null,
          description.takeIf { room != null && roomDetails })
      }) { Text(stringResource(R.string.online_room_save_changes)) }
    },
    dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
  )
}

@Composable
private fun RoomCapacityPicker(capacity: Int, maximum: Int, minimum: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
  Text(stringResource(R.string.online_room_capacity))
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    (2..maximum).forEach { count ->
      FilterChip(selected = capacity == count, onClick = { onSelect(count) },
        enabled = enabled && count >= minimum, label = { Text(count.toString()) })
    }
  }
}

@Composable
private fun BlockedPlayersContent(players: List<RoomPlayer>, enabled: Boolean, onUnblock: (RoomPlayer) -> Unit) {
  if (players.isEmpty()) Text(stringResource(R.string.online_room_blocked_empty))
  players.forEach { player ->
    TextButton(enabled = enabled, onClick = { onUnblock(player) }) {
      Text(stringResource(R.string.online_room_unblock_player, player.name))
    }
  }
}

@Composable
private fun ConfirmModeration(prompt: ModerationPrompt, onDismiss: () -> Unit, onConfirm: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(prompt.action.label)) },
    text = {
      Text(when (prompt.action) {
        ModerationAction.KICK -> stringResource(R.string.online_room_kick_confirm, checkNotNull(prompt.target).name)
        ModerationAction.REVOKE -> stringResource(R.string.online_room_revoke_confirm)
        ModerationAction.BLOCK -> stringResource(
          if (prompt.room.isOwner) R.string.online_room_block_owner_confirm else R.string.online_room_block_guest_confirm,
          checkNotNull(prompt.target).name,
        )
      })
    },
    confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(prompt.action.label)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
  )
}

internal fun roomError(code: String): Int = when (code) {
  "invalid_invite", "invite_not_found" -> R.string.online_error_invite
  "invite_expired", "invite_revoked" -> R.string.online_error_expired
  "room_full" -> R.string.online_error_full
  "invalid_friend_code" -> R.string.online_error_friend_code
  "friends_recovery_invalid" -> R.string.online_error_friend_recovery
  "friend_unavailable" -> R.string.online_error_friend_unavailable
  "friend_list_full" -> R.string.online_error_friend_limit
  "friend_invite_unavailable" -> R.string.online_error_friend_invite
  "friend_in_room" -> R.string.online_error_friend_in_room
  "friends_device_unknown", "friends_device_exists", "invalid_friends_device" -> R.string.online_error_friend_profile
  "invalid_room_password" -> R.string.online_error_room_password
  "room_password_required" -> R.string.online_room_password_required
  "room_password_incorrect" -> R.string.online_error_room_password_incorrect
  "invalid_room_region" -> R.string.online_error_room_region
  "invalid_room_discord" -> R.string.online_error_room_discord
  "public_room_unavailable" -> R.string.online_catalog_room_unavailable
  "catalog_disabled" -> R.string.online_catalog_disabled
  "rate_limited" -> R.string.online_error_rate_limited
  "invalid_name" -> R.string.online_error_invalid_name
  "invalid_description" -> R.string.online_hub_invalid_description
  "capacity_below_members" -> R.string.online_error_capacity_below_members
  "admission_denied" -> R.string.online_error_admission_denied
  "moderation_limit" -> R.string.online_error_moderation_limit
  "missing_game", "local_disc_required" -> R.string.online_error_missing
  "incompatible_edition", "unsupported_profile" -> R.string.online_error_edition
  "incompatible_title_update" -> R.string.online_error_tu
  "incompatible_mods" -> R.string.online_error_mods
  "insignia_required" -> R.string.online_error_insignia_required
  "already_in_other_room" -> R.string.online_error_other_room
  "membership_inactive", "waiting_for_peer", "stale_generation" -> R.string.online_error_peer
  "game_running" -> R.string.online_error_running
  else -> R.string.online_error_network
}
