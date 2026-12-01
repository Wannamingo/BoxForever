package com.rfandango.haku_x.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.rfandango.haku_x.ReplayBuffer

/** The game process accesses launcher-owned settings here. */
class GameSettingsProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val app = context ?: return null
    if (method == REPLAY_DURATION) {
      return Bundle().apply { putInt(REPLAY_DURATION, AppPrefs(app).replayDuration) }
    }
    if (method != SET_PICTURE || arg.isNullOrBlank() || extras == null ||
      !extras.containsKey(CONTRAST) || !extras.containsKey(GAMMA)) return null
    val saved = GameOverrides(app, arg).setPicturePreview(extras.getInt(CONTRAST), extras.getInt(GAMMA))
    return Bundle().apply { putBoolean(SAVED, saved) }
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
    selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

  companion object {
    private const val SET_PICTURE = "setPicture"
    private const val CONTRAST = "contrast"
    private const val GAMMA = "gamma"
    private const val SAVED = "saved"
    private const val REPLAY_DURATION = "replayDuration"

    internal fun replayDuration(context: Context): Int {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      return runCatching {
        context.contentResolver.call(endpoint, REPLAY_DURATION, null, null)
          ?.getInt(REPLAY_DURATION, ReplayBuffer.DEFAULT_SECONDS)
      }.onFailure { Log.w("hakuX-settings", "Could not read the replay duration", it) }
        .getOrNull()?.takeIf { it in ReplayBuffer.DURATIONS } ?: ReplayBuffer.DEFAULT_SECONDS
    }

    internal fun savePicture(context: Context, game: String, contrast: Int, gamma: Int): Boolean {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply {
        putInt(CONTRAST, contrast)
        putInt(GAMMA, gamma)
      }
      return runCatching { context.contentResolver.call(endpoint, SET_PICTURE, game, values)?.getBoolean(SAVED) }
        .onFailure { Log.w("hakuX-settings", "Could not store picture controls", it) }.getOrNull() == true
    }
  }
}
