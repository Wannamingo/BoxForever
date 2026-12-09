package com.rfandango.haku_x.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/** The queue survives the game process exiting and waits for network access. */
internal class CloudGameDataJob : JobService() {
  private var running: AtomicBoolean? = null

  override fun onStartJob(params: JobParameters): Boolean {
    val active = AtomicBoolean(true)
    running = active
    Thread({
      var complete = true
      for (id in CloudGameData.ids(this)) {
        if (!active.get()) break
        if (!CloudGameData.sync(this, id, active::get)) complete = false
      }
      if (active.getAndSet(false)) jobFinished(params, !complete)
    }, "UDATA cloud sync").start()
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean {
    running?.set(false)
    return true
  }

  companion object {
    private const val JOB_ID = 0x55444154

    fun schedule(context: Context) {
      if (!CloudSaves.isConnected(context) || CloudGameData.ids(context).isEmpty()) return
      val scheduler = context.getSystemService(JobScheduler::class.java)
      if (scheduler.getPendingJob(JOB_ID) != null) return
      scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, CloudGameDataJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setMinimumLatency(500)
        .setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        .setPersisted(true)
        .build())
    }
  }
}
