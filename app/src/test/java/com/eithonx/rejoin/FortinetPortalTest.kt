package com.eithonx.rejoin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.InputStream
import java.nio.charset.StandardCharsets

class FortinetPortalTest {
    @Test fun usesTheCurrentRedirect() {
        val result = InternetVerifier.interpretPublicHttp(
            "HTTP/1.1 302 Found\r\nLocation: http://172.16.2.1:1000/fgtauth?fresh-token", ""
        )
        assertEquals(InternetVerifier.State.PORTAL, result?.state)
        assertEquals("/fgtauth?fresh-token", result?.portalPath)
    }

    @Test fun classifiesRedirectsBeforeVerification() {
        val secure = InternetVerifier.interpretPublicHttp(
            "HTTP/1.1 302 Found\r\nLocation: https://172.16.2.1:1000/fgtauth", ""
        )
        val changed = InternetVerifier.interpretPublicHttp(
            "HTTP/1.1 302 Found\r\nLocation: https://other.test/portal", ""
        )
        assertEquals(InternetVerifier.State.SECURE_PORTAL, secure?.state)
        assertEquals(InternetVerifier.State.UNSUPPORTED_PORTAL, changed?.state)
        assertNull(secure?.portalPath)
        assertNull(changed?.portalPath)
    }

    @Test fun ordinaryHttpRedirectDoesNotObscureVerifiedInternet() {
        val redirected = InternetVerifier.interpretPublicHttp(
            "HTTP/1.1 301 Moved Permanently\r\nLocation: https://1.1.1.1/cdn-cgi/trace", ""
        )
        assertEquals(InternetVerifier.State.UNSUPPORTED_PORTAL, redirected?.state)
        val result = InternetVerifier.resolveProbes(
            redirected,
            https = { InternetVerifier.Result(InternetVerifier.State.ONLINE, "HTTPS verified") },
            wifiState = { InternetVerifier.State.UNKNOWN }
        )
        assertEquals(InternetVerifier.State.ONLINE, result.state)
        assertNull(result.portalPath)
    }

    @Test fun ambiguousRedirectUsesAndroidValidationOrKeepsSignInPaused() {
        val redirected = InternetVerifier.Result(InternetVerifier.State.UNSUPPORTED_PORTAL, "Redirect")
        val https = { InternetVerifier.Result(InternetVerifier.State.UNKNOWN, "HTTPS inconclusive") }
        val online = InternetVerifier.resolveProbes(redirected, https) { InternetVerifier.State.ONLINE }
        val captive = InternetVerifier.resolveProbes(redirected, https) { InternetVerifier.State.PORTAL }
        assertEquals(InternetVerifier.State.ONLINE, online.state)
        assertEquals(InternetVerifier.State.UNSUPPORTED_PORTAL, captive.state)
        assertNull(captive.portalPath)
    }

    @Test fun confirmedCampusPortalAndCertificateFailuresRemainActionable() {
        val portal = InternetVerifier.Result(InternetVerifier.State.PORTAL, "Portal", "/fgtauth")
        val recognized = InternetVerifier.resolveProbes(portal, { error("Portal was already identified") }) {
            InternetVerifier.State.ONLINE
        }
        val certificate = InternetVerifier.resolveProbes(
            InternetVerifier.Result(InternetVerifier.State.UNSUPPORTED_PORTAL, "Redirect"),
            https = { InternetVerifier.Result(InternetVerifier.State.CERTIFICATE_ERROR, "Certificate failed") },
            wifiState = { InternetVerifier.State.ONLINE }
        )
        assertEquals(InternetVerifier.State.PORTAL, recognized.state)
        assertEquals("/fgtauth", recognized.portalPath)
        assertEquals(InternetVerifier.State.CERTIFICATE_ERROR, certificate.state)
    }

    @Test fun ignoresRejectionMessagesInScripts() {
        assertFalse(FortinetPortal.rejectsCredentials("<script>const message = 'invalid password';</script>"))
        assertTrue(FortinetPortal.rejectsCredentials("<p>Invalid <strong>username</strong> or password.</p>"))
    }

    @Test fun validatesFormActionsAndDestinations() {
        assertEquals("/", FortinetPortal.requestPath("/", fromGateway = true))
        assertEquals("/login?next=home", FortinetPortal.requestPath("/login?next=home", fromGateway = true))
        assertNull(FortinetPortal.requestPath("http://example.test:1000/fgtauth"))
        assertNull(FortinetPortal.requestPath("//example.test/login", fromGateway = true))
        assertNull(FortinetPortal.requestPath("http://user@172.16.2.1:1000/login"))
        assertNull(FortinetPortal.requestPath("http://172.16.2.1:1000/login/../fgtauth"))
        assertNull(FortinetPortal.requestPath("https://172.16.2.1:1000/login"))
    }

    private class StallingAfterPayloadStream(payload: String) : InputStream() {
        private val bytes = payload.toByteArray(StandardCharsets.ISO_8859_1)
        private var pos = 0

        override fun read(): Int {
            if (pos >= bytes.size) throw AssertionError("Read past complete HTTP payload")
            return bytes[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) throw AssertionError("Blocked waiting for TCP EOF")
            val count = minOf(len, bytes.size - pos)
            System.arraycopy(bytes, pos, b, off, count)
            pos += count
            return count
        }
    }

    @Test fun stopsReadingImmediatelyWhenContentLengthIsSatisfied() {
        val raw = "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello"
        val response = FortinetPortal.readHttpResponse(StallingAfterPayloadStream(raw), 4096)
        assertEquals(raw, response)
    }

    @Test fun stopsReadingImmediatelyOnChunkedTerminator() {
        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n"
        val response = FortinetPortal.readHttpResponse(StallingAfterPayloadStream(raw), 4096)
        assertEquals(raw, response)
    }

    @Test fun stopsReadingImmediatelyOnRedirectWithLocation() {
        val raw = "HTTP/1.1 302 Found\r\nLocation: http://172.16.2.1:1000/fgtauth?0123\r\n\r\n"
        val response = FortinetPortal.readHttpResponse(StallingAfterPayloadStream(raw), 4096)
        assertNotNull(response)
        assertTrue(response!!.contains("Location: http://172.16.2.1:1000/fgtauth?0123"))
    }

    @Test fun rejectsUnsafeQueryCharactersAndDetectsChunkedHeaders() {
        assertEquals("/login?", FortinetPortal.requestPath("/login?", fromGateway = true))
        assertNull(FortinetPortal.requestPath("/login?a=1 b=2", fromGateway = true))
        assertNull(FortinetPortal.requestPath("/login?a=1\n", fromGateway = true))
        assertNull(FortinetPortal.requestPath("/login?a=1\nb=2", fromGateway = true))
        assertTrue(FortinetPortal.isChunkedTransfer("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked"))
        assertFalse(FortinetPortal.isChunkedTransfer("HTTP/1.1 200 OK\r\nContent-Length: 10"))
    }

    @Test fun extractsOnlyActualLoginFormAndIgnoresComments() {
        val html = """
            <!-- <form method="post" action="/evil"><input name="magic" value="fake"><input name="username"><input name="password"></form> -->
            <script>var s = '<form method="post" action="/script"><input name="magic" value="bad"><input name="username"><input name="password"></form>';</script>
            <form method="post" action="/stale"><input name="magic" value=""><input name="username"><input name="password"></form>
            <form method="get" action="/search"><input name="q" value="help"></form>
            <form method=post action=/fgtauth>
                <input type=hidden name=magic value=real-token/>
                <input type=hidden name=url value=http://1.1.1.1/cdn-cgi/trace>
                <input type="text" name="username"/>
                <input type="password" name="password"/>
            </form>
        """.trimIndent()
        val parsed = FortinetLoginV2.extractLoginForm(html)
        assertNotNull(parsed)
        assertEquals("/fgtauth", parsed!!.attributes["action"])
        assertEquals("post", parsed.attributes["method"])
        assertTrue(parsed.hasFreshMagic)
        assertEquals("real-token", parsed.fields.first { it.first == "magic" }.second)
        assertEquals("http://1.1.1.1/cdn-cgi/trace", parsed.fields.first { it.first == "url" }.second)
        assertFalse(parsed.fields.any { it.first == "q" })
    }

    @Test fun chunkedEncodingIgnoresContentLengthPerRfc9112() {
        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 9999\r\n\r\n5\r\nhello\r\n0\r\n\r\n"
        val response = FortinetPortal.readHttpResponse(StallingAfterPayloadStream(raw), 4096)
        assertEquals(raw, response)
    }
}
