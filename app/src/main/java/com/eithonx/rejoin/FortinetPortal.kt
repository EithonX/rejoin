package com.eithonx.rejoin

import android.system.ErrnoException
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

internal object FortinetPortal {
    const val HOST = "172.16.2.1"
    const val PORT = 1000

    private val routes = setOf("/login", "/fgtauth", "/portal")
    private val embeddedLink = Regex(
        """http://172\.16\.2\.1:1000/[^\s"'<>\\]+""", RegexOption.IGNORE_CASE
    )
    private val pathCharacters = Regex("[a-zA-Z0-9/._-]+")
    private val queryCharacters = Regex("""[a-zA-Z0-9._~:/?@!$&'()*+,;=%-]+""")
    private val hiddenBlocks = Regex("""<script\b[^>]*>.*?</script\s*>|<style\b[^>]*>.*?</style\s*>|<!--.*?-->""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val htmlTags = Regex("""<[^>]+>""")
    private val whitespace = Regex("""\s+""")
    private val rejectionMessages = listOf(
        "invalid password", "invalid username", "authentication failed", "login failed",
        "incorrect password", "incorrect username", "invalid credentials", "incorrect credentials"
    )
    private val contentLengthRegex = Regex("""(?im)^Content-Length:\s*(\d+)""")
    private val chunkedHeaderRegex = Regex("""(?im)^Transfer-Encoding:.*\bchunked\b""")
    private val statusCodeRegex = Regex("""^HTTP/\d(?:\.\d)?\s+(\d{3})""")
    private val locationHeaderRegex = Regex("""(?im)^Location:\s*[^\r\n]+""")

    private val activeConnections = ConcurrentHashMap<Thread, Closeable>()

    fun registerActiveConnection(closeable: Closeable) {
        activeConnections[Thread.currentThread()] = closeable
    }

    fun unregisterActiveConnection(closeable: Closeable) {
        activeConnections.remove(Thread.currentThread(), closeable)
    }

    fun closeActiveConnection(thread: Thread) {
        val target = activeConnections.remove(thread)
        try { target?.close() } catch (_: Exception) {}
    }

    fun isSocketPermissionDenied(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(8).any { cause ->
            cause.message?.contains("EPERM", ignoreCase = true) == true ||
                runCatching {
                    (cause as? ErrnoException)?.errno == OsConstants.EPERM
                }.getOrDefault(false)
        }

    fun stripHiddenBlocks(html: String): String = html.replace(hiddenBlocks, " ")

    fun rejectsCredentials(html: String): Boolean {
        val text = stripHiddenBlocks(html).replace(htmlTags, " ")
            .replace("&nbsp;", " ").replace(whitespace, " ")
        return rejectionMessages.any { text.contains(it, ignoreCase = true) }
    }

    fun requestPath(link: String, fromGateway: Boolean = false): String? {
        if (link.contains('\r') || link.contains('\n')) return null
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
        if (uri.rawFragment != null || uri.rawUserInfo != null) return null
        if (uri.isAbsolute) {
            if (!uri.scheme.equals("http", true) || uri.host != HOST || uri.port != PORT) return null
        } else if (!fromGateway || uri.rawAuthority != null || !link.trimStart().startsWith("/")) {
            return null
        }
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        if (!pathCharacters.matches(path) || path.startsWith("//") || uri.normalize().rawPath != uri.rawPath)
            return null
        if (path != "/" && routes.none { path == it || path.startsWith("$it/") }) return null
        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrEmpty() && !queryCharacters.matches(rawQuery)) return null
        return path + (rawQuery?.let { "?$it" } ?: "")
    }

    fun redirectPath(location: String?, body: String): String? {
        if (!location.isNullOrBlank()) return requestPath(location)
        return embeddedLink.find(body)?.value?.let { requestPath(it.replace("&amp;", "&")) }
    }

    fun isChunkedTransfer(headers: String): Boolean = chunkedHeaderRegex.containsMatchIn(headers)

    fun unchunk(raw: String): String? {
        val output = StringBuilder()
        var pos = 0
        repeat(1024) {
            val eol = raw.indexOf("\r\n", pos)
            if (eol < 0) return null
            val size = raw.substring(pos, eol).substringBefore(';').trim()
                .toIntOrNull(16) ?: return null
            if (size == 0) return output.toString()
            pos = eol + 2
            if (size < 0 || size > 65536 || pos + size + 2 > raw.length) return null
            output.append(raw, pos, pos + size)
            pos += size + 2
        }
        return null
    }

    private fun findHeaderEnd(bytes: ByteArray, startFrom: Int): Int {
        val limit = bytes.size - 3
        var i = maxOf(0, startFrom)
        while (i < limit) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()) {
                return i
            }
            i++
        }
        return -1
    }

    private fun endsWithChunkTerminator(bytes: ByteArray, bodyStart: Int): Boolean {
        val bodyLen = bytes.size - bodyStart
        if (bodyLen == 5) {
            return bytes[bodyStart] == '0'.code.toByte() &&
                bytes[bodyStart + 1] == 13.toByte() &&
                bytes[bodyStart + 2] == 10.toByte() &&
                bytes[bodyStart + 3] == 13.toByte() &&
                bytes[bodyStart + 4] == 10.toByte()
        }
        if (bodyLen >= 7) {
            val idx = bytes.size - 7
            return bytes[idx] == 13.toByte() &&
                bytes[idx + 1] == 10.toByte() &&
                bytes[idx + 2] == '0'.code.toByte() &&
                bytes[idx + 3] == 13.toByte() &&
                bytes[idx + 4] == 10.toByte() &&
                bytes[idx + 5] == 13.toByte() &&
                bytes[idx + 6] == 10.toByte()
        }
        return false
    }

    fun readHttpResponse(input: InputStream, maxBytes: Int): String? {
        val buf = ByteArray(2048)
        val out = ByteArrayOutputStream()
        var headerEnd = -1
        var contentLength = -1
        var isChunked = false
        var isRedirect = false
        var hasLocation = false
        var scannedTo = 0
        var timedOut = false
        val deadlineNs = System.nanoTime() + 10_000_000_000L
        while (out.size() < maxBytes) {
            if (System.nanoTime() > deadlineNs) {
                timedOut = true
                break
            }
            val n = try {
                input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
            } catch (_: IOException) {
                if (out.size() == 0) return null
                break
            }
            if (n <= 0) break
            out.write(buf, 0, n)
            val bytes = out.toByteArray()
            if (headerEnd < 0) {
                val cut = findHeaderEnd(bytes, scannedTo - 3)
                scannedTo = bytes.size
                if (cut >= 0) {
                    headerEnd = cut
                    val headers = String(bytes, 0, cut, StandardCharsets.ISO_8859_1)
                    isChunked = isChunkedTransfer(headers)
                    contentLength = if (isChunked) -1
                        else contentLengthRegex.find(headers)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
                    val code = statusCodeRegex.find(headers)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    isRedirect = code in 300..399
                    hasLocation = locationHeaderRegex.containsMatchIn(headers)
                }
            }
            if (headerEnd >= 0) {
                val bodyStart = headerEnd + 4
                val bodySize = bytes.size - bodyStart
                if (contentLength >= 0 && bodySize >= contentLength) break
                if (isRedirect && hasLocation && contentLength <= 0 && !isChunked) break
                if (isChunked && endsWithChunkTerminator(bytes, bodyStart)) break
            }
        }
        return if (timedOut || out.size() == 0) null else out.toString(StandardCharsets.ISO_8859_1.name())
    }

    fun isSecureRedirect(location: String?): Boolean {
        val uri = runCatching { URI(location?.trim() ?: return false) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) && uri.host == HOST && uri.rawUserInfo == null
    }
}
