package com.rfandango.haku_x.online

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.rfandango.haku_x.LauncherActivity

internal class RoomInviteActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (intent.action == Intent.ACTION_VIEW) {
      intent.dataString?.let { RoomInviteLinks.token(it, RoomClient.origin) }?.let { token ->
        startActivity(Intent(this, LauncherActivity::class.java).putExtra(INVITE, token))
      }
    }
    finish()
  }

  companion object {
    const val INVITE = "online_invite_token"
  }
}
