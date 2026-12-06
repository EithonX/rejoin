package com.eithonx.rejoin

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

internal object ReleaseUpdates {
    private const val CHECK_INTERVAL_MS = 5 * 60 * 1000L

    enum class Check { IDLE, CHECKING, CURRENT, AVAILABLE, NO_RELEASE, UNAVAILABLE }
    enum class DownloadError { NETWORK, VERIFICATION, INCOMPATIBLE }

    var available by mutableStateOf<ReleaseUpdate?>(null)
        private set
    var check by mutableStateOf(Check.IDLE)
        private set
    var downloading by mutableStateOf(false)
        private set
    var readyFile by mutableStateOf<File?>(null)
        private set
    var readyVersion by mutableStateOf<String?>(null)
        private set
    var lastDownloadError by mutableStateOf<DownloadError?>(null)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var loaded = false
    private var lastAttempt: Long? = null
    private var lastReconnectAttempt: Long? = null
    private var retryOnFailure = false

    fun refresh(context: Context, manual: Boolean = false, connectionRestored: Boolean = false) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
        if (!loaded) {
            loaded = true
            available = prefs.getString("github_asset_v1", null)?.let { json ->
                runCatching { metadata(JSONObject(json)) }.getOrNull()
            }?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
            if (available != null) check = Check.AVAILABLE
        }
        if (downloading) return
        if (check == Check.CHECKING) {
            retryOnFailure = retryOnFailure || connectionRestored
            return
        }
        if (connectionRestored && check != Check.UNAVAILABLE) return
        val now = SystemClock.elapsedRealtime()
        val last = if (connectionRestored) lastReconnectAttempt else lastAttempt
        if (!manual && last != null && now - last < CHECK_INTERVAL_MS) return
        lastAttempt = now
        if (connectionRestored) lastReconnectAttempt = now
        check = Check.CHECKING
        worker.execute {
            val result = runCatching(::fetchLatest)
            main.post {
                if (result.isSuccess) {
                    val release = result.getOrNull()
                    val update = release?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
                    available = update
                    prefs.edit().putString("github_asset_v1", update?.let(::json)?.toString()).apply()
                    check = when {
                        update != null -> Check.AVAILABLE
                        release == null -> Check.NO_RELEASE
                        else -> Check.CURRENT
                    }
                    if (check == Check.CURRENT) {
                        readyFile = null
                        readyVersion = null
                        worker.execute {
                            File(app.cacheDir, "updates/$UPDATE_APK").delete()
                        }
                    } else if (update != null && readyVersion != update.version) {
                        readyFile = null
                        readyVersion = null
                        checkCachedUpdate(app, update)
                    }
                } else check = if (result.exceptionOrNull() is FeedUnavailable) Check.NO_RELEASE
                    else Check.UNAVAILABLE
                val retry = retryOnFailure
                retryOnFailure = false
                if (retry && check == Check.UNAVAILABLE) refresh(app, connectionRestored = true)
            }
        }
    }

    fun clearDownloadError() {
        lastDownloadError = null
    }

    fun checkCachedUpdate(context: Context, update: ReleaseUpdate?) {
        if (update == null || downloading) return
        val app = context.applicationContext
        worker.execute {
            val file = cachedUpdateFile(app, update)
            main.post {
                if (!downloading && available?.version == update.version) {
                    readyFile = file
                    readyVersion = if (file != null) update.version else null
                }
            }
        }
    }

    fun verifyReadyAndRun(context: Context, file: File, onVerified: (File?) -> Unit) {
        val app = context.applicationContext
        val update = available
        worker.execute {
            val verified = if (update != null && file.isFile) cachedUpdateFile(app, update) else null
            main.post {
                if (verified == null) {
                    readyFile = null
                    readyVersion = null
                }
                onVerified(verified)
            }
        }
    }

    fun download(context: Context, update: ReleaseUpdate, onReady: (File) -> Unit = {}) {
        if (downloading || !update.isNewerThan(BuildConfig.VERSION_NAME)) return
        downloading = true
        readyFile = null
        readyVersion = null
        lastDownloadError = null
        val app = context.applicationContext
        worker.execute {
            val result = runCatching { verifiedApk(app, update) }
            main.post {
                downloading = false
                val file = result.getOrNull()
                if (file != null) {
                    readyFile = file
                    readyVersion = update.version
                    onReady(file)
                } else {
                    lastDownloadError = when (result.exceptionOrNull()) {
                        is InvalidApk -> DownloadError.VERIFICATION
                        is IncompatibleApk -> DownloadError.INCOMPATIBLE
                        else -> DownloadError.NETWORK
                    }
                }
            }
        }
    }

    private fun fetchLatest(): ReleaseUpdate? {
        val releases = get("https://api.github.com/repos/$RELEASE_REPO/releases?per_page=20", feed = true) {
            JSONArray(readText(it, 1_000_000))
        }
        val includePrerelease = '-' in BuildConfig.VERSION_NAME
        val candidates = buildList {
            for (i in 0 until releases.length()) {
                val release = releases.optJSONObject(i) ?: continue
                if (release.optBoolean("draft") || (!includePrerelease && release.optBoolean("prerelease"))) continue
                val assets = release.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    if (asset.optString("name") != UPDATE_APK || asset.optString("state") != "uploaded") continue
                    ReleaseUpdate.parse(release.optString("tag_name"), asset.optLong("size"),
                        asset.optString("digest"))?.let(::add)
                }
            }
        }
        return ReleaseUpdate.latest(candidates)
    }

    private fun metadata(json: JSONObject) = ReleaseUpdate.parse(
        json.optString("tag"), json.optLong("size"), json.optString("digest")
    )

    private fun json(update: ReleaseUpdate) = JSONObject()
        .put("tag", update.tag).put("size", update.size).put("digest", "sha256:${update.sha256}")

    private fun verifiedApk(context: Context, update: ReleaseUpdate): File {
        val folder = File(context.cacheDir, "updates")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Update cache unavailable")
        val apk = File(folder, UPDATE_APK)
        val partial = File(folder, "download.part.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val count = get(update.apkUrl) { input ->
                partial.outputStream().use { output ->
                    transfer(input, update.size) { bytes, size ->
                        output.write(bytes, 0, size)
                        digest.update(bytes, 0, size)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (count != update.size || hash != update.sha256) throw InvalidApk()
            verifyPackage(context, partial, update)
            if (apk.exists()) apk.delete()
            if (!partial.renameTo(apk)) throw IOException("Could not save verified update")
            return apk
        } finally {
            partial.delete()
        }
    }

    private fun sha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrNull()

    internal fun cachedUpdateFile(context: Context, update: ReleaseUpdate?): File? {
        if (update == null) return null
        val apk = File(context.cacheDir, "updates/$UPDATE_APK")
        if (!apk.isFile || apk.length() != update.size) return null
        if (sha256(apk) != update.sha256) return null
        return runCatching {
            verifyPackage(context, apk, update)
            apk
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(context: Context, apk: File, update: ReleaseUpdate) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val archive = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apk.absolutePath, flags)
        } ?: throw InvalidApk()
        val installed = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(context.packageName, flags)
        }
        fun code(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
            else info.versionCode.toLong()
        fun signaturesMatch(installedInfo: PackageInfo, archiveInfo: PackageInfo): Boolean {
            if (Build.VERSION.SDK_INT >= 28) {
                val installedSigning = installedInfo.signingInfo ?: return false
                val archiveSigning = archiveInfo.signingInfo ?: return false
                val installedContents = installedSigning.apkContentsSigners.orEmpty().toSet()
                val archiveContents = archiveSigning.apkContentsSigners.orEmpty().toSet()
                if (installedContents.isEmpty() || archiveContents.isEmpty()) return false
                if (installedSigning.hasMultipleSigners() || archiveSigning.hasMultipleSigners()) {
                    return installedContents == archiveContents
                }
                val archiveHistory = archiveSigning.signingCertificateHistory.orEmpty().toSet() + archiveContents
                return installedContents.all { it in archiveHistory }
            }
            val installedSigs = installedInfo.signatures.orEmpty().toSet()
            val archiveSigs = archiveInfo.signatures.orEmpty().toSet()
            return installedSigs.isNotEmpty() && archiveSigs == installedSigs
        }
        if (archive.packageName != installed.packageName || code(archive) <= code(installed) ||
            archive.versionName != update.version || !signaturesMatch(installed, archive)) {
            throw InvalidApk()
        }
        if (Build.VERSION.SDK_INT >= 24 &&
            (archive.applicationInfo?.minSdkVersion ?: 0) > Build.VERSION.SDK_INT) throw IncompatibleApk()
    }

    private fun readText(input: InputStream, maxSize: Long): String {
        val output = ByteArrayOutputStream()
        transfer(input, maxSize) { bytes, size -> output.write(bytes, 0, size) }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun transfer(input: InputStream, limit: Long, consume: (ByteArray, Int) -> Unit): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val size = input.read(buffer)
            if (size < 0) return total
            total += size
            if (total > limit) throw IOException("Transfer too large")
            consume(buffer, size)
        }
    }

    private val hosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com")

    private fun <T> get(address: String, feed: Boolean = false, read: (InputStream) -> T): T {
        var url = URL(address)
        repeat(5) {
            if (url.protocol != "https" || url.host !in hosts || url.userInfo != null ||
                url.port !in listOf(-1, 443)) throw IOException("Untrusted release host")
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 12000
                connection.setRequestProperty("User-Agent", "Rejoin-Android")
                if (url.host == "api.github.com") connection.setRequestProperty("Accept", "application/vnd.github+json")
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use(read)
                    301, 302, 303, 307, 308 -> url = URL(url,
                        connection.getHeaderField("Location") ?: throw IOException("Missing release redirect"))
                    404 -> if (feed) throw FeedUnavailable() else throw IOException("Release asset unavailable")
                    else -> throw IOException("Release request failed")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many release redirects")
    }

    private class FeedUnavailable : IOException()
    private class InvalidApk : IOException()
    private class IncompatibleApk : IOException()
}
