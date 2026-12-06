package com.eithonx.rejoin

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object RecoveryScheduler {
    const val JOB_ID = 417
    const val EVENT_JOB_ID = 418
    internal const val ACTION_CAPTIVE_PORTAL = "com.eithonx.rejoin.ACTION_CAPTIVE_PORTAL"
    internal const val ACTION_IDLE_CHECK = "com.eithonx.rejoin.ACTION_IDLE_CHECK"
    internal const val ACTION_WIFI_JOINED = "com.eithonx.rejoin.ACTION_WIFI_JOINED"
    private const val PROFILE = "profile"
    private const val SCHEDULE_SCHEMA = 2

    internal val backgroundExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val eventsRegistered = AtomicBoolean(false)

    private fun scheduler(context: Context): JobScheduler =
        context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

    internal fun wifiRequest(captiveOnly: Boolean = false): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .apply {
                if (captiveOnly) addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            }
            .build()

    private fun wifiConstraint(builder: JobInfo.Builder): JobInfo.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            builder.setRequiredNetwork(wifiRequest())
        else builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
        return builder
    }

    private fun periodAndFlex(context: Context): Pair<Long, Long> =
        if (RecoveryPrefs.mode(context) == RecoveryPolicy.Mode.RESPONSIVE)
            Pair(15L * 60_000L, 5L * 60_000L)
        else Pair(30L * 60_000L, 10L * 60_000L)

    private fun JobScheduler.periodicJob(): JobInfo? =
        if (Build.VERSION.SDK_INT >= 24) getPendingJob(JOB_ID)
        else allPendingJobs.firstOrNull { it.id == JOB_ID }

    fun active(context: Context): Boolean = scheduler(context).periodicJob() != null

    fun schedulePeriodic(context: Context): Boolean {
        if (!RecoveryPrefs.enabled(context)) return false
        val (period, flex) = periodAndFlex(context)
        val job = wifiConstraint(JobInfo.Builder(
            JOB_ID, ComponentName(context, ProbeJobService::class.java)
        )).apply {
            if (Build.VERSION.SDK_INT >= 24) setPeriodic(period, flex)
            else setPeriodic(period)
            setPersisted(true)
        }.build()
        return try {
            val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
            val manager = scheduler(context)
            val old = manager.periodicJob()
            val schemaMatches = prefs.getInt("schedule_schema", 0) == SCHEDULE_SCHEMA
            if (old != null && old.isPeriodic && old.intervalMillis == period && schemaMatches) return true
            val ok = manager.schedule(job) == JobScheduler.RESULT_SUCCESS
            if (ok) prefs.edit()
                .putInt("schedule_schema", SCHEDULE_SCHEMA)
                .apply()
            ok
        } catch (_: Exception) { false }
    }

    fun scheduleEvent(
        context: Context,
        delayMs: Long = 15_000L,
        network: Network? = null,
        skipCandidateCheck: Boolean = false
    ): Boolean {
        if (!RecoveryPrefs.enabled(context)) return false
        if (!skipCandidateCheck && eventCandidate(context, network) == null) return false
        val delay = delayMs.coerceIn(5_000L, 2L * 60_000L)
        val job = wifiConstraint(
            JobInfo.Builder(EVENT_JOB_ID, ComponentName(context, ProbeJobService::class.java))
        ).apply {
            setMinimumLatency(delay)
            setOverrideDeadline(delay + 30_000L)
        }.build()
        return try {
            scheduler(context).schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (_: Exception) { false }
    }

    private fun wifiIntent(context: Context): PendingIntent {
        val appCtx = context.applicationContext
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            appCtx, 81,
            Intent(appCtx, NetworkWakeReceiver::class.java).apply { action = ACTION_CAPTIVE_PORTAL },
            flags
        )
    }

    private fun wifiJoinedIntent(context: Context): PendingIntent {
        val appCtx = context.applicationContext
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            appCtx, 83,
            Intent(appCtx, NetworkWakeReceiver::class.java).apply { action = ACTION_WIFI_JOINED },
            flags
        )
    }

    private fun idleAlarmIntent(context: Context): PendingIntent {
        val appCtx = context.applicationContext
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            appCtx, 82,
            Intent(appCtx, NetworkWakeReceiver::class.java).apply { action = ACTION_IDLE_CHECK },
            flags
        )
    }

    fun registerWifiEvents(context: Context, force: Boolean = false): Boolean {
        if (!RecoveryPrefs.enabled(context)) return false
        val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
        val hasError = prefs.getString("last_register_error", null) != null
        if (!force && eventsRegistered.get() && !hasError) return true
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val portalPi = wifiIntent(context)
        val joinedPi = wifiJoinedIntent(context)
        return try {
            runCatching { cm.unregisterNetworkCallback(portalPi) }
            runCatching { cm.unregisterNetworkCallback(joinedPi) }
            cm.registerNetworkCallback(wifiRequest(captiveOnly = true), portalPi)
            cm.registerNetworkCallback(wifiRequest(captiveOnly = false), joinedPi)
            eventsRegistered.set(true)
            prefs.edit().remove("last_register_error").apply()
            true
        } catch (e: Exception) {
            eventsRegistered.set(false)
            prefs.edit()
                .putString("last_register_error", "${e.javaClass.simpleName}: ${e.message}")
                .apply()
            false
        }
    }

    internal fun scheduleIdleCheck(
        context: Context,
        outcome: RecoveryPolicy.Outcome? = null,
        force: Boolean = false,
        wifiSnapshot: WifiProbe.Snapshot? = null
    ) {
        if (!RecoveryPrefs.enabled(context)) {
            cancelIdleCheck(context)
            return
        }
        if (outcome?.stopsAutomaticSubmission == true) {
            cancelIdleCheck(context)
            return
        }
        val wifi = wifiSnapshot ?: WifiProbe.current(context)
        val profile = wifi?.let { TrustedNetworks.find(context, it) }
        if (profile == null) {
            cancelIdleCheck(context)
            return
        }
        val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()
        val mode = RecoveryPrefs.mode(context)
        val delayMs = when (outcome) {
            RecoveryPolicy.Outcome.COOLDOWN,
            RecoveryPolicy.Outcome.FAILED,
            RecoveryPolicy.Outcome.PORTAL_FORM_FAILED,
            RecoveryPolicy.Outcome.VERIFY_FAILED -> {
                val account = CredentialVault.resolve(context, profile)
                val streak = account?.let { CredentialVault.failureStreak(context, it) } ?: 1
                RecoveryPolicy.failureCooldownMs(streak.coerceAtLeast(1)).coerceAtLeast(2 * 60_000L)
            }
            else -> RecoveryPolicy.minutes(mode, outcome ?: RecoveryPolicy.Outcome.HEALTHY) * 60_000L
        }
        if (!force) {
            val storedElapsed = prefs.getLong("next_idle_check_elapsed", 0L)
            val remaining = storedElapsed - elapsedNow
            if (remaining > 30_000L && remaining <= delayMs) return
        }
        armIdleAlarm(context, delayMs)
    }

    internal fun scheduleFallbackIdleAlarm(context: Context, delayMs: Long = 15L * 60_000L) {
        if (!RecoveryPrefs.enabled(context)) return
        armIdleAlarm(context, delayMs)
    }

    private fun armIdleAlarm(context: Context, delayMs: Long) {
        val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val triggerAtElapsed = elapsedNow + delayMs
        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsed,
                idleAlarmIntent(context)
            )
            prefs.edit()
                .putLong("next_idle_check_at", now + delayMs)
                .putLong("next_idle_check_elapsed", triggerAtElapsed)
                .apply()
        } catch (_: Exception) {}
    }

    internal fun cancelIdleCheck(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java).cancel(idleAlarmIntent(context))
        } catch (_: Exception) {}
        context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE).edit()
            .remove("next_idle_check_at")
            .remove("next_idle_check_elapsed")
            .apply()
    }

    internal fun recordBackgroundStart(context: Context) {
        context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE).edit()
            .putString("background_state", "checking")
            .apply()
    }

    internal fun finishBackgroundRun(context: Context, result: SessionEngine.Result?) {
        if (result == null || result.busy) return
        val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("background_state", "finished")
            .putLong("background_last_finished", System.currentTimeMillis())
            .putString("background_last_result", result.message.take(220))
            .apply()
        scheduleIdleCheck(context, result.outcome, force = true, wifiSnapshot = result.wifi)
    }

    internal fun eventCandidate(context: Context, network: Network? = null): WifiProbe.Snapshot? {
        val prefs = context.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("http_opt_in", false)) return null
        val wifi = WifiProbe.current(context, network) ?: return null
        val profile = TrustedNetworks.find(context, wifi) ?: return null
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.getNetworkCapabilities(wifi.network) ?: return null
        return wifi.takeIf { CredentialVault.hasLoginFor(context, profile) }
    }

    fun disable(context: Context) {
        eventsRegistered.set(false)
        val manager = scheduler(context)
        manager.cancel(JOB_ID)
        manager.cancel(EVENT_JOB_ID)
        cancelIdleCheck(context)
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(wifiIntent(context)) }
            runCatching { cm.unregisterNetworkCallback(wifiJoinedIntent(context)) }
        } catch (_: Exception) {}
    }

    fun initialize(context: Context) {
        if (!RecoveryPrefs.enabled(context)) return
        registerWifiEvents(context, force = true)
        schedulePeriodic(context)
        scheduleEvent(context, 60_000L, skipCandidateCheck = true)
        scheduleIdleCheck(context, force = true)
    }
}

class NetworkWakeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != RecoveryScheduler.ACTION_CAPTIVE_PORTAL &&
            action != RecoveryScheduler.ACTION_IDLE_CHECK &&
            action != RecoveryScheduler.ACTION_WIFI_JOINED) return
        val appCtx = context.applicationContext
        if (!RecoveryPrefs.enabled(appCtx)) return

        val network = if (action == RecoveryScheduler.ACTION_CAPTIVE_PORTAL ||
            action == RecoveryScheduler.ACTION_WIFI_JOINED) {
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK)
            }
        } else null

        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val workerThread = AtomicReference<Thread?>(null)
        var future: Future<*>? = null

        val watchdog = Runnable {
            if (finished.compareAndSet(false, true)) {
                future?.cancel(true)
                workerThread.get()?.let(FortinetPortal::closeActiveConnection)
                when (action) {
                    RecoveryScheduler.ACTION_CAPTIVE_PORTAL ->
                        RecoveryScheduler.scheduleEvent(appCtx, 5_000L, network, skipCandidateCheck = true)
                    RecoveryScheduler.ACTION_IDLE_CHECK -> {
                        RecoveryScheduler.scheduleEvent(appCtx, 5_000L, null, skipCandidateCheck = true)
                        RecoveryScheduler.scheduleFallbackIdleAlarm(appCtx)
                    }
                }
                pending.finish()
            }
        }
        mainHandler.postDelayed(watchdog, 8_000L)

        future = RecoveryScheduler.backgroundExecutor.submit {
            workerThread.set(Thread.currentThread())
            try {
                if (action == RecoveryScheduler.ACTION_WIFI_JOINED) {
                    var wifi = WifiProbe.current(appCtx, network)
                    if (wifi == null) {
                        Thread.sleep(600L)
                        wifi = WifiProbe.current(appCtx, network)
                    }
                    val profile = wifi?.let { TrustedNetworks.find(appCtx, it) }
                    if (!finished.get() && wifi != null && profile != null) {
                        RecoveryScheduler.scheduleIdleCheck(appCtx, wifiSnapshot = wifi, force = false)
                        val cm = appCtx.getSystemService(ConnectivityManager::class.java)
                        val caps = cm.getNetworkCapabilities(wifi.network)
                        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                        val prefs = appCtx.getSharedPreferences("profile", Context.MODE_PRIVATE)
                        val observation = ConnectionObservation.read(prefs, profile.id, wifi)
                        val freshOnline = observation?.state == InternetVerifier.State.ONLINE
                        if (!validated || !freshOnline) {
                            RecoveryScheduler.scheduleEvent(appCtx, 5_000L, wifi.network, skipCandidateCheck = true)
                        }
                    }
                } else {
                    val result = SessionEngine.run(
                        appCtx,
                        requiredNetwork = network,
                        skipConfirmDelay = true
                    )
                    if (!finished.get()) {
                        if (result.busy) {
                            when (action) {
                                RecoveryScheduler.ACTION_CAPTIVE_PORTAL ->
                                    RecoveryScheduler.scheduleEvent(appCtx, 5_000L, network, skipCandidateCheck = true)
                                RecoveryScheduler.ACTION_IDLE_CHECK ->
                                    RecoveryScheduler.scheduleIdleCheck(appCtx, RecoveryPolicy.Outcome.UNKNOWN, force = true)
                            }
                        } else {
                            RecoveryScheduler.finishBackgroundRun(appCtx, result)
                            if (action == RecoveryScheduler.ACTION_CAPTIVE_PORTAL &&
                                result.outcome == RecoveryPolicy.Outcome.UNKNOWN
                            ) {
                                RecoveryScheduler.scheduleEvent(appCtx, 15_000L, network, skipCandidateCheck = true)
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                workerThread.set(null)
                Thread.interrupted()
                mainHandler.removeCallbacks(watchdog)
                if (finished.compareAndSet(false, true)) pending.finish()
            }
        }
    }
}

class RestoreAfterBootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val appCtx = context.applicationContext
            val pending = goAsync()
            RecoveryScheduler.backgroundExecutor.execute {
                try {
                    RecoveryScheduler.initialize(appCtx)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
