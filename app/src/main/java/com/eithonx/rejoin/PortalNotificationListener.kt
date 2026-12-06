package com.eithonx.rejoin

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.atomic.AtomicLong

class PortalNotificationListener : NotificationListenerService() {
    private val lastTriggeredAt = AtomicLong(0L)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val appCtx = applicationContext
        if (!RecoveryPrefs.enabled(appCtx)) return
        val notification = sbn.notification ?: return
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.channelId else null
        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        if (!isPortalNotification(sbn.packageName, channelId, sbn.tag, title, text)) return

        val cm = appCtx.getSystemService(ConnectivityManager::class.java)
        val portalNetwork = findPortalWifiNetwork(cm) ?: return
        val now = SystemClock.elapsedRealtime()
        val prev = lastTriggeredAt.get()
        if (prev > 0L && now - prev < 5_000L) return

        RecoveryScheduler.backgroundExecutor.execute {
            try {
                val result = try {
                    SessionEngine.run(
                        appCtx,
                        requiredNetwork = portalNetwork,
                        skipConfirmDelay = true
                    )
                } catch (_: RuntimeException) {
                    SessionEngine.Result("Background check couldn’t finish", RecoveryPolicy.Outcome.FAILED)
                }
                if (!result.busy) {
                    lastTriggeredAt.set(SystemClock.elapsedRealtime())
                }
                RecoveryScheduler.finishBackgroundRun(
                    appCtx,
                    result,
                    RecoveryScheduler.WAKE_SOURCE_NOTIFICATION
                )
            } finally {
                Thread.interrupted()
            }
        }
    }

    private fun findPortalWifiNetwork(cm: ConnectivityManager): Network? {
        var unvalidatedWifi: Network? = null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return network
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && unvalidatedWifi == null) {
                unvalidatedWifi = network
            }
        }
        return unvalidatedWifi
    }

    companion object {
        private val PORTAL_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.android.networkstack",
            "com.google.android.networkstack",
            "com.android.captiveportallogin",
            "com.google.android.captiveportallogin"
        )

        internal fun isPortalNotification(
            packageName: String?,
            channelId: String?,
            tag: String?,
            title: String?,
            text: String?
        ): Boolean {
            if (packageName !in PORTAL_PACKAGES) return false
            if (packageName != "android" && packageName != "com.android.systemui") return true
            if (channelId?.contains("network", ignoreCase = true) == true) return true
            if (tag?.contains("network", ignoreCase = true) == true ||
                tag?.contains("connectivity", ignoreCase = true) == true ||
                tag?.contains("captive", ignoreCase = true) == true) return true
            val combined = "${title.orEmpty()} ${text.orEmpty()}".lowercase()
            return combined.contains("sign in") ||
                combined.contains("log in") ||
                combined.contains("captive") ||
                combined.contains("wi-fi") ||
                combined.contains("wifi")
        }

        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, PortalNotificationListener::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (nm.isNotificationListenerAccessGranted(component)) return true
            }
            val flat = component.flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            return enabled.split(':').any {
                it.equals(flat, ignoreCase = true) ||
                    ComponentName.unflattenFromString(it) == component
            }
        }

        fun settingsIntent(context: Context): Intent {
            val component = ComponentName(context, PortalNotificationListener::class.java)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    component.flattenToString()
                )
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
        }
    }
}
