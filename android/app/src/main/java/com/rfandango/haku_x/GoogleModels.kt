package com.rfandango.haku_x

import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Main-thread owner. Cancelling the UI wait detaches it from the SDK task.
 * An already approved Android download can finish in the background. */
internal class GoogleModels(context: Context, source: String, target: String) : ModelLoader {
  private val app = context.applicationContext
  private val plan = ModelPlan(source, target)
  override val confirmation = app.getString(R.string.tr_google_download, source.uppercase(), target.uppercase())
  private var wait: Job? = null

  override fun close() { wait?.cancel(); wait = null }

  override fun check(approved: Boolean, report: (ModelStatus) -> Unit) {
    close()
    val job = CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.LAZY) {
      fun emit(state: ModelStatus) {
        ensureActive()
        if (BuildConfig.DEBUG) Log.i(TAG, "${plan.source}->${plan.target} $state Google")
        report(state)
      }
      emit(ModelStatus.CHECKING)
      try {
        GameLanguage.initialize(app)
        if (plan.source == plan.target) { emit(ModelStatus.READY); return@launch }
        val manager = RemoteModelManager.getInstance()
        val attempted = mutableSetOf<String>()
        while (true) {
          val installed = withTimeout(12_000) {
            manager.getDownloadedModels(TranslateRemoteModel::class.java).awaitModel().map { it.language }.toSet()
          }
          when (val next = plan.decide(installed, approved, attempted)) {
            ModelPlan.Action.Ready -> { emit(ModelStatus.READY); return@launch }
            ModelPlan.Action.Confirm -> { emit(ModelStatus.MISSING); return@launch }
            ModelPlan.Action.Incomplete -> { emit(ModelStatus.ERROR); return@launch }
            is ModelPlan.Action.Download -> {
              val network = app.getSystemService(ConnectivityManager::class.java)
              val caps = network.getNetworkCapabilities(network.activeNetwork)
              if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
                emit(ModelStatus.NETWORK)
                return@launch
              }
              emit(ModelStatus.DOWNLOADING)
              attempted += next.code
              val model = TranslateRemoteModel.Builder(next.code).build()
              withTimeout(90_000) {
                val task = manager.download(model, DownloadConditions.Builder().build())
                val monitor = if (BuildConfig.DEBUG) launch(Dispatchers.IO) {
                  while (isActive) { delay(10_000); traceTransfer() }
                } else null
                try { task.awaitModel() } finally { monitor?.cancel() }
              }
              // Re-read inventory, including the second leg of a non-English pair.
            }
          }
        }
      } catch (_: TimeoutCancellationException) {
        emit(ModelStatus.TIMEOUT)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (e: Exception) {
        val code = (e as? MlKitException)?.errorCode
        Log.w(TAG, "model failure type=${e.javaClass.simpleName} code=$code cause=${e.cause?.javaClass?.simpleName}")
        emit(when (code) {
          MlKitException.NETWORK_ISSUE, MlKitException.UNAVAILABLE -> ModelStatus.NETWORK
          MlKitException.NOT_ENOUGH_SPACE -> ModelStatus.STORAGE
          MlKitException.DEADLINE_EXCEEDED -> ModelStatus.TIMEOUT
          else -> ModelStatus.ERROR
        })
      }
    }
    wait = job
    job.start()
  }

  // Debug only. No URLs, game text or screenshots in application diagnostics.
  private fun traceTransfer() {
    runCatching {
      app.getSystemService(DownloadManager::class.java).query(DownloadManager.Query())?.use { cursor ->
        fun number(key: String) = cursor.getLong(cursor.getColumnIndexOrThrow(key))
        while (cursor.moveToNext()) {
          val uri = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)) ?: continue
          if (!uri.contains("/translate/offline/")) continue
          val status = number(DownloadManager.COLUMN_STATUS)
          val reason = number(DownloadManager.COLUMN_REASON)
          val bytes = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
          val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
          Log.d(TAG, "transfer status=$status reason=$reason bytes=$bytes/$total")
        }
      }
    }
  }

  private suspend fun <T> Task<T>.awaitModel(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { result ->
      if (continuation.isActive) {
        if (result.isSuccessful) continuation.resume(result.result)
        else continuation.resumeWithException(result.exception ?: IllegalStateException("Model task cancelled"))
      }
    }
  }

  private companion object { const val TAG = "BFModels" }
}
