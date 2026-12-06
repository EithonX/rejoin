package com.eithonx.rejoin

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import java.io.File

class AboutActivity : RejoinActivity() {
    private var installPermissionPending = false
    private val installPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val requested = installPermissionPending
            installPermissionPending = false
            if (requested && Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
                ReleaseUpdates.available?.let(::download)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installPermissionPending = savedInstanceState?.getBoolean(KEY_INSTALL_PERMISSION_PENDING) == true
        if (Build.VERSION.SDK_INT >= 24) {
            ReleaseUpdates.checkCachedUpdate(this, ReleaseUpdates.available)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_INSTALL_PERMISSION_PENDING, installPermissionPending)
    }

    override fun onResume() {
        super.onResume()
        ReleaseUpdates.refresh(this)
        if (Build.VERSION.SDK_INT >= 24 && ReleaseUpdates.readyFile == null) {
            ReleaseUpdates.checkCachedUpdate(this, ReleaseUpdates.available)
        }
    }

    @Composable
    override fun Screen() {
        val update = ReleaseUpdates.available
        val check = ReleaseUpdates.check
        val ready = ReleaseUpdates.readyFile?.takeIf {
            Build.VERSION.SDK_INT >= 24 && ReleaseUpdates.readyVersion == update?.version
        }
        val downloadError = ReleaseUpdates.lastDownloadError
        LaunchedEffect(downloadError) {
            if (downloadError != null) {
                ReleaseUpdates.clearDownloadError()
                when (downloadError) {
                    ReleaseUpdates.DownloadError.VERIFICATION ->
                        notice("Update couldn’t be verified", "The APK did not match this installation or release.")
                    ReleaseUpdates.DownloadError.INCOMPATIBLE ->
                        notice("Update unavailable for this phone", "This release needs a newer Android version.")
                    ReleaseUpdates.DownloadError.NETWORK ->
                        notice("Download couldn’t finish", "Check your connection and try again.")
                }
            }
        }
        Page("About") {
            ListGroup {
                Row(Modifier.fillMaxWidth().padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(painterResource(R.drawable.ic_rejoin_mark), null, Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Rejoin", style = MaterialTheme.typography.titleLarge)
                        BodyText("Version ${BuildConfig.VERSION_NAME}")
                    }
                }
            }

            SectionLabel("Updates")
            when {
                ReleaseUpdates.downloading -> {
                    BodyText("Downloading and verifying the APK…")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                ready != null -> PageButton("Install verified update") {
                    install(ready)
                }
                update != null -> {
                    ListGroup {
                        ActionRow("Version ${update.version} available", "Release notes", R.drawable.ic_external) {
                            openLink(update.notesUrl, "Release notes")
                        }
                    }
                    when {
                        Build.VERSION.SDK_INT < 24 -> PageButton("Open release page") {
                            openLink(update.notesUrl, "Release notes")
                        }
                        !BuildConfig.DEBUG -> PageButton("Download update") { requestDownload(update) }
                        else -> BodyText("This debug build uses a different signing key. Get the signed APK from Releases.")
                    }
                }
            }
            if (!ReleaseUpdates.downloading) {
                val message = when (check) {
                    ReleaseUpdates.Check.IDLE, ReleaseUpdates.Check.AVAILABLE -> null
                    ReleaseUpdates.Check.CHECKING -> "Checking GitHub…"
                    ReleaseUpdates.Check.CURRENT -> "You’re up to date."
                    ReleaseUpdates.Check.NO_RELEASE -> "No public release is available yet."
                    ReleaseUpdates.Check.UNAVAILABLE -> "Couldn’t reach GitHub. Try again when you’re online."
                }
                message?.let { BodyText(it) }
                if (check != ReleaseUpdates.Check.CHECKING) {
                    PageButton("Check for updates", filled = false) { ReleaseUpdates.refresh(this, manual = true) }
                }
            }

            SectionLabel("Project")
            ListGroup {
                ActionRow("Developer", "EithonX", R.drawable.ic_external) {
                    openLink("https://github.com/EithonX", "Developer")
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ActionRow("Releases", icon = R.drawable.ic_external) {
                    openLink(RELEASES_PAGE, "Releases")
                }
            }
        }
    }

    private fun requestDownload(update: ReleaseUpdate) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            confirm("Allow Rejoin to install updates",
                "Allow installs from Rejoin in Android settings. Android will ask you to confirm the update.",
                "Open settings", "Cancel") {
                try {
                    installPermissionPending = true
                    installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    installPermissionPending = false
                    notice("Installation settings unavailable", "Open the release page to download the APK.")
                }
            }
        } else download(update)
    }

    private fun download(update: ReleaseUpdate) {
        ReleaseUpdates.download(this, update) { file ->
            if (!isDestroyed && !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                install(file)
            }
        }
    }

    private fun install(file: File) {
        if (Build.VERSION.SDK_INT < 24) {
            openLink(ReleaseUpdates.available?.notesUrl ?: RELEASES_PAGE, "Release notes")
            return
        }
        ReleaseUpdates.verifyReadyAndRun(this, file) { verified ->
            if (isDestroyed || isFinishing) return@verifyReadyAndRun
            if (verified == null) {
                notice("Update couldn’t be verified", "The downloaded APK is missing or failed verification.")
                return@verifyReadyAndRun
            }
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.updates", verified)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: ActivityNotFoundException) {
                notice("Installer unavailable", "Open the release page to install the APK manually.")
            }
        }
    }

    companion object {
        private const val KEY_INSTALL_PERMISSION_PENDING = "install_permission_pending"
    }
}
