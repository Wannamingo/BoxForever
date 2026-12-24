package com.rfandango.haku_x.online

import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Messenger keeps the WebRTC room and microphone in the app process. */
internal class RoomVoiceBridge(
  private val scope: CoroutineScope, private val voice: RoomVoice,
  private val membership: RoomMembership, private val roomId: String,
) {
  private var subscription: Job? = null
  private fun active() = membership.state.value.room?.id == roomId && voice.isForRoom(roomId)
  val binder: IBinder = Messenger(Handler(Looper.getMainLooper()) { message ->
    when (message.what) {
      OBSERVE -> subscribe(message.replyTo)
      LISTEN -> if (active()) voice.listen(message.arg1 != 0)
      TALK -> if (active()) voice.talk(message.arg1 != 0)
      else -> return@Handler false
    }
    true
  }).binder

  private fun subscribe(receiver: Messenger?) {
    subscription?.cancel()
    if (receiver == null) return
    subscription = scope.launch(Dispatchers.Main.immediate) {
      combine(voice.state, membership.state) { state, member ->
        if (member.room?.id == roomId && voice.isForRoom(roomId)) state else RoomVoiceState()
      }.collect { state ->
        try {
          receiver.send(Message.obtain(null, STATE).also {
            it.data = Bundle().apply {
              putBoolean("available", state.available)
              putString("link", state.link.name)
              putBoolean("talking", state.talking)
              putBoolean("requested", state.requested)
              putStringArrayList("speakers", ArrayList(state.speakers))
            }
          })
        } catch (_: RemoteException) {
          if (active()) voice.talk(false)
          cancel()
        }
      }
    }
  }

  fun close() {
    subscription?.cancel()
    if (active()) voice.talk(false)
  }

  companion object {
    const val OBSERVE = 1
    const val LISTEN = 2
    const val TALK = 3
    const val STATE = 4
  }
}
