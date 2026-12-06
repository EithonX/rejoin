package com.eithonx.rejoin

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Future

class ProbeJobService : JobService() {
    private val jobs = mutableMapOf<Int, Future<*>>()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("profile", MODE_PRIVATE) }

    override fun onStartJob(params: JobParameters): Boolean {
        if (!RecoveryPrefs.enabled(this) || jobs.containsKey(params.jobId)) return false
        var futureRef: Future<*>? = null
        val future = RecoveryScheduler.backgroundExecutor.submit {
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
            } finally {
                Thread.interrupted()
            }
            main.post {
                if (jobs[params.jobId] !== futureRef) return@post
                jobs.remove(params.jobId)
                RecoveryScheduler.finishBackgroundRun(applicationContext, result, params.jobId)
                val needsReschedule = params.jobId == RecoveryScheduler.EVENT_JOB_ID && result?.busy == true
                jobFinished(params, needsReschedule)
            }
        }
        futureRef = future
        jobs[params.jobId] = future
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel(true)
        if (jobs.isEmpty()) {
            prefs.edit()
                .putString("background_state", "stopped by Android")
                .putLong("background_last_stopped", System.currentTimeMillis())
                .apply()
        }
        return params.jobId == RecoveryScheduler.EVENT_JOB_ID
    }

    override fun onDestroy() {
        jobs.values.forEach { it.cancel(true) }
        jobs.clear()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
