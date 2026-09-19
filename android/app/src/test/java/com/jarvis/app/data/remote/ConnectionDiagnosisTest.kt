package com.jarvis.app.data.remote

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

/**
 * The settings screen used to print the exception. These pin what it says
 * instead, per failure, because each one has a different fix.
 */
class ConnectionDiagnosisTest {
    private val url = "https://desktop-9629o3k.tail126952.ts.net"

    private fun http(code: Int): HttpException =
        HttpException(Response.error<Any>(code, "".toResponseBody("text/plain".toMediaType())))

    @Test
    fun `what people type becomes a url`() {
        assertEquals("https://dell.tailnet.ts.net", ConnectionDiagnosis.normalise("dell.tailnet.ts.net/ "))
        assertEquals("http://192.168.100.23:8000", ConnectionDiagnosis.normalise("http://192.168.100.23:8000/"))
        assertEquals("", ConnectionDiagnosis.normalise("   "))
    }

    @Test
    fun `the host is what is named, not the scheme or the port`() {
        assertEquals("desktop-9629o3k.tail126952.ts.net", ConnectionDiagnosis.host(url))
        assertEquals("192.168.100.23", ConnectionDiagnosis.host("http://192.168.100.23:8000/x"))
    }

    @Test
    fun `an unknown host points at tailscale or a moved server`() {
        val report = ConnectionDiagnosis.failure(url, UnknownHostException("no address"))
        assertFalse(report.ok)
        assertEquals("Can't find desktop-9629o3k.tail126952.ts.net", report.headline)
        assertTrue(report.detail!!.contains("Tailscale"))
    }

    @Test
    fun `a timeout is the server not answering and keeps the evidence`() {
        val raw = "failed to connect to desktop-qprbui9.tail126952.ts.net/100.99.84.63 (port 443) after 30000ms"
        val report =
            ConnectionDiagnosis.failure("https://desktop-qprbui9.tail126952.ts.net", SocketTimeoutException(raw))
        assertEquals("desktop-qprbui9.tail126952.ts.net is not answering", report.headline)
        assertTrue(report.detail!!.contains(raw))
        assertEquals(
            "192.168.100.23 is not answering",
            ConnectionDiagnosis.failure("http://192.168.100.23:8000", ConnectException("refused")).headline,
        )
    }

    @Test
    fun `a tls failure says https is the problem, not the address`() {
        val report = ConnectionDiagnosis.failure(url, SSLHandshakeException("handshake"))
        assertTrue(report.headline.startsWith("The secure connection"))
        assertTrue(report.detail!!.contains("Tailscale Serve"))
    }

    @Test
    fun `a refused token is reported as the token, not the connection`() {
        for (code in listOf(401, 403)) {
            val report = ConnectionDiagnosis.failure(url, http(code))
            assertFalse(report.ok)
            assertEquals("Reached Jarvis, but the token was refused", report.headline)
        }
        assertTrue(ConnectionDiagnosis.failure(url, http(404)).headline.contains("not Jarvis"))
        assertTrue(ConnectionDiagnosis.failure(url, http(503)).headline.contains("503"))
    }

    @Test
    fun `success names the version and whether the token was proven`() {
        assertEquals(
            "Connected — Jarvis v0.1.0, token accepted",
            ConnectionDiagnosis.success("0.1.0", tokenAccepted = true).headline,
        )
        val refused = ConnectionDiagnosis.success("0.1.0", tokenAccepted = false)
        assertFalse(refused.ok)
        assertTrue(refused.headline.contains("token was refused"))
        assertTrue(ConnectionDiagnosis.success("0.1.0", tokenAccepted = null).ok)
    }
}
