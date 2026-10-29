package com.jarvis.app.sensors

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.jarvis.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Why the phone can't reach the Dell, found out on the spot when he presses Fix (2026-10-29, Brian: "why am I told to fix
 * and when clicked it just goes to settings … actual healing and notice why it failed and instructions to fix it"). In
 * order: the phone's own network, Tailscale on the phone, then the Dell itself, asked directly. What Skye can do it does
 * (send the queue the moment the Dell answers, open Tailscale's switch); the rest is one plain step for him.
 */
object DellReach {
    enum class Cause { NO_INTERNET, TAILSCALE_OFF, DELL_SILENT, BACK }

    data class Verdict(val cause: Cause, val say: String, val opensTailscale: Boolean = false)

    /** Pure: the cause from what the phone sees. */
    fun cause(internet: Boolean?, overTailnet: Boolean, vpnUp: Boolean?, dellAnswered: Boolean): Cause =
        when {
            dellAnswered -> Cause.BACK
            internet == false -> Cause.NO_INTERNET
            overTailnet && vpnUp == false -> Cause.TAILSCALE_OFF
            else -> Cause.DELL_SILENT
        }

    suspend fun diagnose(context: Context, container: AppContainer): Verdict =
        withContext(Dispatchers.IO) {
            val base = container.settings.baseUrl.first()
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
            val internet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val answered =
                runCatching {
                    val c = java.net.URL(base.trimEnd('/') + "/healthz").openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 6_000
                    c.readTimeout = 6_000
                    (c.responseCode == 200).also { c.disconnect() }
                }.getOrDefault(false)
            val pending = runCatching { container.database.outboxDao().pending().size }.getOrDefault(0)
            when (cause(internet, SelfHealing.tailnet(base), vpn, answered)) {
                Cause.BACK -> {
                    // Send what waited, now.
                    runCatching {
                        val token = container.settings.token.first()
                        if (token.isNotBlank()) container.outbox.drain(container.api(base), "Bearer $token")
                    }
                    Verdict(Cause.BACK, "The Dell is answering. Sending the $pending writes that waited.")
                }
                Cause.NO_INTERNET -> Verdict(Cause.NO_INTERNET, "Your phone has no internet right now. Writes wait on the phone and send by themselves when it's back.")
                Cause.TAILSCALE_OFF -> Verdict(Cause.TAILSCALE_OFF, "Tailscale is off on your phone, so the Dell can't be reached. Turn it on in the Tailscale app (opening it now).", opensTailscale = true)
                Cause.DELL_SILENT ->
                    Verdict(
                        Cause.DELL_SILENT,
                        "Your phone's side is fine, but the Dell isn't answering. It may be off, asleep or restarting. If it's on, Skye's server restarts itself within 10 minutes; else switch the Dell on.",
                    )
            }
        }

    fun openTailscale(context: Context) {
        context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}
