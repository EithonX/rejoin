package com.eithonx.rejoin

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference

class ProbeJobService : JobService() {
    private val jobs = mutableMapOf<Int, Pair<Future<*>, AtomicReference<Thread?>>>()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("profile", MODE_PRIVATE) }

    override fun onStartJob(params: JobParameters): Boolean {
        if (!RecoveryPrefs.enabled(this) || jobs.containsKey(params.jobId)) return false
        val threadRef = AtomicReference<Thread?>(null)
        var futureRef: Future<*>? = null
        val future = RecoveryScheduler.backgroundExecutor.submit {
            threadRef.set(Thread.currentThread())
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
                threadRef.set(null)
                Thread.interrupted()
            }
            if (result != null) {
                RecoveryScheduler.finishBackgroundRun(applicationContext, result)
            } else if (params.jobId == RecoveryScheduler.EVENT_JOB_ID) {
                RecoveryScheduler.scheduleIdleCheck(applicationContext, force = false)
            }
            main.post {
                if (jobs[params.jobId]?.first !== futureRef) return@post
                jobs.remove(params.jobId)
                val needsReschedule = params.jobId == RecoveryScheduler.EVENT_JOB_ID && result?.busy == true
                jobFinished(params, needsReschedule)
            }
        }
        futureRef = future
        jobs[params.jobId] = future to threadRef
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.let { (future, threadRef) ->
            threadRef.get()?.let(FortinetPortal::closeActiveConnection)
            future.cancel(true)
        }
        if (jobs.isEmpty()) {
            prefs.edit().putString("background_state", "stopped by Android").apply()
        }
        return params.jobId == RecoveryScheduler.EVENT_JOB_ID
    }

    override fun onDestroy() {
        jobs.values.forEach { (future, threadRef) ->
            threadRef.get()?.let(FortinetPortal::closeActiveConnection)
            future.cancel(true)
        }
        jobs.clear()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
