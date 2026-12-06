package com.eithonx.rejoin

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.os.Handler
import android.os.Looper

class ProbeJobService : JobService() {
    private val jobs = mutableMapOf<Int, Thread>()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("profile", MODE_PRIVATE) }

    override fun onStartJob(params: JobParameters): Boolean {
        if (!RecoveryPrefs.enabled(this) || jobs.containsKey(params.jobId)) return false
        RecoveryScheduler.recordBackgroundStart(applicationContext)

        val thread = Thread({
            val result = try {
                val network = if (Build.VERSION.SDK_INT >= 28) params.network else null
                if (params.jobId == RecoveryScheduler.EVENT_JOB_ID) {
                    val wifi = RecoveryScheduler.eventCandidate(applicationContext, network)
                    wifi?.let { SessionEngine.run(applicationContext, requiredNetwork = it.network) }
                } else {
                    SessionEngine.run(applicationContext, requiredNetwork = network)
                }
            } catch (_: RuntimeException) {
                SessionEngine.Result("Background check couldn’t finish", RecoveryPolicy.Outcome.FAILED)
            }
            val completed = Thread.currentThread()
            main.post {
                if (jobs[params.jobId] !== completed) return@post
                jobs.remove(params.jobId)
                RecoveryScheduler.finishBackgroundRun(applicationContext, result, params.jobId)
                jobFinished(params, false)
            }
        }, "Rejoin-background-check")
        jobs[params.jobId] = thread
        thread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.interrupt()
        if (jobs.isEmpty()) {
            prefs.edit()
                .putString("background_state", "stopped by Android")
                .putLong("background_last_stopped", System.currentTimeMillis())
                .apply()
        }
        return false
    }

    override fun onDestroy() {
        jobs.values.forEach(Thread::interrupt)
        jobs.clear()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
