package com.jarvis.app.data.remote

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * What a connection check found, in the owner's words.
 *
 * A raw exception on the settings screen — "failed to connect to
 * desktop-qprbui9.tail126952.ts.net/100.99.84.63 (port 443) from
 * /100.96.41.34 (port 56224) after 30000ms" — is evidence, not an answer.
 * The answer is *what to do*: turn Tailscale on, fix the name, mint a token.
 * The evidence stays in [detail] so a wrong diagnosis is still arguable.
 */
data class ConnectionReport(val ok: Boolean, val headline: String, val detail: String?)

object ConnectionDiagnosis {
    /** Trim, default to https, drop a trailing slash. What people type is not a URL. */
    fun normalise(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val withScheme =
            if (trimmed.contains("://")) trimmed else "https://$trimmed"
        return withScheme
    }

    fun host(url: String): String {
        val withoutScheme = url.substringAfter("://", url)
        return withoutScheme.substringBefore('/').substringBefore(':').ifEmpty { url }
    }

    fun success(version: String, tokenAccepted: Boolean?): ConnectionReport =
        when (tokenAccepted) {
            true -> ConnectionReport(true, "Connected — Jarvis v$version, token accepted", null)
            false ->
                ConnectionReport(
                    false,
                    "Reached Jarvis v$version, but the token was refused",
                    "Mint a new one on the Dell and paste it above, then Save.",
                )
            null -> ConnectionReport(true, "Connected — Jarvis v$version", "No token to check yet.")
        }

    fun failure(url: String, error: Throwable): ConnectionReport {
        val host = host(url)
        val raw = error.message?.takeIf { it.isNotBlank() }
        val http = error as? retrofit2.HttpException
        return when {
            http != null && (http.code() == 401 || http.code() == 403) ->
                ConnectionReport(
                    false,
                    "Reached Jarvis, but the token was refused",
                    "Mint a new one on the Dell and paste it above, then Save.",
                )
            http != null && http.code() == 404 ->
                ConnectionReport(
                    false,
                    "Something answered at $host, but it is not Jarvis",
                    "Check the address. Over Tailscale Serve there is no port; on the same " +
                        "Wi-Fi it is http://<ip>:8000.",
                )
            http != null ->
                ConnectionReport(false, "Jarvis answered with HTTP ${http.code()}", raw)
            error is UnknownHostException ->
                ConnectionReport(
                    false,
                    "Can't find $host",
                    "If that is a Tailscale name, Tailscale needs to be on. If the server " +
                        "moved to another machine, its name moved with it — check Settings on " +
                        "the Dell for the current one.",
                )
            error is SSLException ->
                ConnectionReport(
                    false,
                    "The secure connection to $host failed",
                    "The address is probably right but HTTPS is not set up there. Either set " +
                        "up Tailscale Serve on the Dell, or use http:// with the port.",
                )
            error is ConnectException || error is InterruptedIOException ->
                ConnectionReport(
                    false,
                    "$host is not answering",
                    "The server may be down, or Tailscale is off on one end. " +
                        (raw ?: "Timed out."),
                )
            else -> ConnectionReport(false, "Couldn't reach Jarvis", raw ?: error.toString())
        }
    }
}
