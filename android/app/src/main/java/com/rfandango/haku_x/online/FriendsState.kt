package com.rfandango.haku_x.online

import org.json.JSONObject

internal data class FriendEntry(val id: String, val name: String, val relation: String, val presence: String)
internal data class FriendInvitation(
  val id: String, val sender: String, val profile: RoomProfile, val requiresPassword: Boolean,
)
internal data class FriendsState(
  val name: String, val code: String, val showPresence: Boolean,
  val players: List<FriendEntry>, val invites: List<FriendInvitation>,
) {
  val pending get() = invites.size + players.count { it.relation == "incoming" }
}

internal fun JSONObject.friendsState(): FriendsState {
  val players = getJSONArray("players")
  val invites = getJSONArray("invites")
  return FriendsState(getString("name"), getString("code"), getBoolean("showPresence"),
    List(players.length()) { index ->
      val player = players.getJSONObject(index)
      val id = player.getString("id")
      if (!RoomClient.idPattern.matches(id)) throw RoomFailure("invalid_player")
      FriendEntry(id, player.getString("name"), player.getString("relation"), player.getString("presence"))
    },
    List(invites.length()) { index ->
      val invite = invites.getJSONObject(index)
      val id = invite.getString("id")
      if (!RoomClient.idPattern.matches(id)) throw RoomFailure("invalid_invite")
      FriendInvitation(id, invite.getString("senderName"),
        RoomProfile.read(invite.getJSONObject("profile")), invite.getBoolean("requiresPassword"))
    })
}
