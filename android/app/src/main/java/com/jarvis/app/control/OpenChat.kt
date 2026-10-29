package com.jarvis.app.control

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Open the chat someone is waiting in (redesign v2, 2026-10-14). Replying from Skye's card failed after a restart
 * ("That chat's reply box has gone"), and Brian would rather open the app: so a tap opens the chat itself, the first way
 * that works — the chat's latest notification, WhatsApp by the number, Instagram by the handle, else the app.
 */
object OpenChat {
    sealed interface Way {
        data object Notification : Way

        data class Link(val url: String, val pkg: String) : Way

        data class App(val pkg: String) : Way
    }

    private val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")
    private const val INSTAGRAM = "com.instagram.android"

    /** The ways to try, in order. Pure, so the order is tested off a phone. */
    fun ways(pkg: String?, chat: String, hasNotification: Boolean): List<Way> {
        val out = mutableListOf<Way>()
        if (hasNotification) out += Way.Notification
        val digits = chat.filter { it.isDigit() }
        val looksLikeNumber = chat.trim().matches(Regex("""^\+?[\d\s()-]{9,}$""")) && digits.length in 9..15
        if (pkg in WHATSAPP && looksLikeNumber) out += Way.Link("https://wa.me/$digits", pkg!!)
        val handle = chat.trim().removePrefix("@")
        if (pkg == INSTAGRAM && handle.matches(Regex("""^[A-Za-z0-9._]{2,30}$"""))) out += Way.Link("https://ig.me/m/$handle", pkg)
        if (pkg != null) out += Way.App(pkg)
        return out
    }

    /** Open [chat] (as the notification named it) from [pkg]; false when nothing could. */
    fun open(context: Context, pkg: String?, chat: String): Boolean {
        val pending = Replies.opener(pkg, chat)
        for (way in ways(pkg, chat, pending != null)) {
            val ok =
                runCatching {
                    when (way) {
                        Way.Notification -> pending!!.send()
                        is Way.Link -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(way.url)).setPackage(way.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        is Way.App -> context.startActivity(context.packageManager.getLaunchIntentForPackage(way.pkg)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }.isSuccess
            if (ok) return true
        }
        return false
    }
}
