package com.eithonx.rejoin

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

abstract class RejoinActivity : ComponentActivity() {
    private var dialog by mutableStateOf<(@Composable () -> Unit)?>(null)

    private val wifiPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onWifiPermissionResult()
        if (!hasWifiAccess()) explainWifiAccess()
    }

    private val backgroundLocation =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            onWifiPermissionResult()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.load(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val initialDark = Appearance.current.isDark(systemDark)
        val initialBars = if (initialDark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, 0xFF171B20.toInt())
        enableEdgeToEdge(statusBarStyle = initialBars, navigationBarStyle = initialBars)
        setContent {
            val dark = Appearance.current.isDark(isSystemInDarkTheme())
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, 0xFF171B20.toInt())
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            RejoinTheme(dark) {
                Screen()
                dialog?.invoke()
            }
        }
    }

    @Composable
    protected abstract fun Screen()

    @Composable
    protected fun Page(title: String, content: @Composable () -> Unit) {
        RejoinPage(title, onBack = ::finish, content = content)
    }

    protected fun open(activity: Class<out ComponentActivity>) {
        startActivity(Intent(this, activity))
    }

    protected fun notice(title: String, detail: String) {
        confirm(title, detail, "OK")
    }

    protected fun confirm(
        title: String,
        detail: String,
        action: String,
        cancel: String? = null,
        onConfirm: () -> Unit = {}
    ) {
        showDialog { dismiss ->
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(title) },
                text = { Text(detail) },
                confirmButton = { TextButton(onClick = { dismiss(); onConfirm() }) { Text(action) } },
                dismissButton = cancel?.let { label ->
                    { TextButton(onClick = dismiss) { Text(label) } }
                }
            )
        }
    }

    protected fun showDialog(content: @Composable (() -> Unit) -> Unit) {
        dialog = { content { dialog = null } }
    }

    protected fun hasWifiAccess() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    protected fun requestWifiAccess() {
        wifiPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    protected open fun onWifiPermissionResult() = Unit

    protected fun explainWifiAccess() {
        confirm("Allow precise location",
            "Android requires precise location permission to identify your Wi-Fi. In app settings, go to Permissions → Location.",
            "Open app settings", "Cancel", ::openAppSettings)
    }

    protected fun resolveBackgroundIssue(issue: BackgroundHealth.Issue) {
        when (issue) {
            BackgroundHealth.Issue.LOCATION_OFF ->
                safeStartActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "Location settings")
            BackgroundHealth.Issue.BACKGROUND_LOCATION -> {
                val prefs = getSharedPreferences("profile", MODE_PRIVATE)
                if (Build.VERSION.SDK_INT == 29 && !prefs.getBoolean("background_prompted", false)) {
                    prefs.edit().putBoolean("background_prompted", true).apply()
                    backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else openAppSettings()
            }
            BackgroundHealth.Issue.NO_JOB -> {
                if (RecoveryPrefs.enable(this)) onWifiPermissionResult()
                else notice("Couldn’t restart checks", "Try again in a moment.")
            }
            BackgroundHealth.Issue.OPTIMIZED -> requestUnrestrictedBattery()
            else -> openAppSettings()
        }
    }

    protected fun requestUnrestrictedBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", packageName, null)))
        } catch (_: ActivityNotFoundException) {
            safeStartActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), "Battery settings")
        }
    }

    protected fun openNotificationListenerSettings() {
        try {
            startActivity(PortalNotificationListener.settingsIntent(this))
        } catch (_: ActivityNotFoundException) {
            safeStartActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), "Notification access")
        }
    }

    protected fun openAppSettings() {
        safeStartActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            "App settings"
        )
    }

    protected fun safeStartActivity(intent: Intent, fallbackTitle: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            notice(fallbackTitle, "This settings screen is unavailable on your device.")
        }
    }

    protected fun openSignInPage() {
        WifiProbe.currentAsync(this) { snapshot ->
            if (isDestroyed || isFinishing) return@currentAsync
            if (snapshot == null || TrustedNetworks.find(this, snapshot) == null) {
                notice("Connect to saved Wi-Fi", "Join a saved network before opening its sign-in page.")
                return@currentAsync
            }
            openLink("http://${FortinetPortal.HOST}:${FortinetPortal.PORT}/login?", "Sign-in page")
        }
    }

    protected fun openLink(url: String, title: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            notice(title, "No browser is available to open this link.")
        }
    }
}
