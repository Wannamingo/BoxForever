package com.rfandango.haku_x.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.rfandango.haku_x.R
import okhttp3.Call
import java.util.concurrent.atomic.AtomicBoolean

internal class CompatibilityReportJob : JobService() {
  private var running: AtomicBoolean? = null
  @Volatile private var call: Call? = null

  override fun onStartJob(params: JobParameters): Boolean {
    val active = AtomicBoolean(true)
    running = active
    Thread({
      var retry = false
      try {
        val outbox = AutomaticCompatibilityReport.outbox(this)
        for (payload in outbox.pending()) {
          if (!active.get()) break
          try {
            val request = AutomaticCompatibilityReport.newCall(payload)
            call = request
            if (!active.get()) { request.cancel(); break }
            val receipt = AutomaticCompatibilityReport.deliver(request)
            outbox.finish(payload, receipt)
            if (active.get()) message(getString(R.string.automatic_report_received, receipt))
          } catch (_: AutomaticCompatibilityReport.Rejected) {
            outbox.finish(payload, null)
            if (active.get()) message(getString(R.string.automatic_report_rejected))
          } catch (_: Exception) {
            retry = true
            break
          } finally { call = null }
        }
      } catch (_: Exception) { retry = true }
      if (active.getAndSet(false)) jobFinished(params, retry)
    }, "CompatibilityReport").start()
    return true
  }

  private fun message(text: String) {
    Handler(Looper.getMainLooper()).post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
  }

  override fun onStopJob(params: JobParameters): Boolean {
    running?.set(false)
    call?.cancel()
    return true
  }

  companion object {
    const val JOB_ID = 0x434F4D50

    fun schedule(context: Context) {
      if (!AutomaticCompatibilityReport.available || AutomaticCompatibilityReport.outbox(context).pending().isEmpty()) return
      context.getSystemService(JobScheduler::class.java).schedule(
        JobInfo.Builder(JOB_ID, ComponentName(context, CompatibilityReportJob::class.java))
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setMinimumLatency(500)
          .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
          .setPersisted(true)
          .build())
    }
  }
}
