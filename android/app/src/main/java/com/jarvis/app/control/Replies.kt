package com.jarvis.app.control

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification

/**
 * "Reply to Kevin: on my way" (2026-10-11). A chat's notification carries its own reply box (the one under
 * a WhatsApp message in the shade); Jarvis keeps the latest one per chat and, on his yes, answers through
 * it, so the words go from his own account exactly as typed. Only chats that wrote to him recently, and
 * never without his yes: sending speaks for him (SENSITIVE, always asked).
 */
object Replies {
    data class Chat(val app: String, val name: String, val action: PendingIntent, val input: RemoteInput, val at: Long)

    private const val KEEP_MS = 24 * 60 * 60_000L
    private val chats = LinkedHashMap<String, Chat>()

    /** Each chat's latest notification tap (redesign v2): what opens that chat, kept beside the reply box. */
    private val opens = LinkedHashMap<String, Pair<PendingIntent, Long>>()

    /** The latest tap that opens [chat] in [pkg], while it is within a day; null otherwise. */
    fun opener(pkg: String?, chat: String, now: Long = System.currentTimeMillis()): PendingIntent? =
        synchronized(opens) {
            opens.entries.filter { (k, v) -> now - v.second <= KEEP_MS && k.endsWith("|" + chatOf(chat).lowercase()) && (pkg == null || k.startsWith("$pkg|")) }
                .maxByOrNull { it.value.second }?.value?.first
        }

    /** The app's name as he says it. */
    fun appName(pkg: String): String =
        when (pkg) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            "org.telegram.messenger" -> "Telegram"
            "com.google.android.apps.messaging" -> "Messages"
            "com.instagram.android" -> "Instagram"
            else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }

    /** A posted notification: keep its reply box under the chat's name, when it has one. */
    fun heard(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        val shown = (n.extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: n.extras?.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.let(::chatOf)
        if (!shown.isNullOrBlank() && n.contentIntent != null) {
            synchronized(opens) {
                opens.entries.removeIf { sbn.postTime - it.value.second > KEEP_MS }
                opens["${sbn.packageName}|${shown.lowercase()}"] = n.contentIntent to sbn.postTime
            }
        }
        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true } ?: return
        val input = reply.remoteInputs.first { it.allowFreeFormInput }
        val extras = n.extras ?: return
        // A group shows "Group: Sender" or its conversation title; the chat is what a reply goes to.
        val name = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.let(::chatOf) ?: return
        if (name.isBlank()) return
        synchronized(chats) {
            chats.entries.removeIf { sbn.postTime - it.value.at > KEEP_MS }
            chats["${sbn.packageName}|${name.lowercase()}"] = Chat(sbn.packageName, name, reply.actionIntent, input, sbn.postTime)
        }
    }

    /** "Kevin (2 messages)", "Kevin: ", "COSC 434 Class: Mary" → the chat's name. */
    fun chatOf(title: String): String = title.replace(Regex("""\s*\(\d+ (?:new )?messages?\)\s*$"""), "").substringBefore(": ").trim()

    /**
     * Which chat, and what to say: "Kevin I'm on my way" said with no colon is split where a chat's name ends —
     * the longest run of his first words that is a chat's name, or the start of exactly one. Null when no chat
     * fits or nothing is left to send.
     */
    fun split(who: String, text: String, names: List<String>): Pair<String, String>? {
        val words = who.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        for (k in minOf(5, words.size) downTo 1) {
            val head = words.take(k).joinToString(" ")
            val rest = (words.drop(k).joinToString(" ") + " " + text).trim()
            if (rest.isEmpty()) continue
            val name =
                names.firstOrNull { it.equals(head, ignoreCase = true) }
                    ?: names.filter { it.lowercase().startsWith(head.lowercase() + " ") }.singleOrNull()
                    ?: continue
            return name to rest
        }
        // Said with a colon but spelt loosely ("kevn: …"): the nearest name.
        if (text.isNotBlank()) com.jarvis.app.capture.Commands.bestMatch(who, names)?.let { return it to text.trim() }
        return null
    }

    /** The chat and the words for a reply he asked for, among the chats that wrote lately. */
    fun resolve(who: String, text: String, now: Long = System.currentTimeMillis()): Pair<Chat, String>? {
        val live = synchronized(chats) { chats.values.filter { now - it.at <= KEEP_MS }.toList() }
        val (name, words) = split(who, text, live.map { it.name }.distinct()) ?: return null
        return (live.filter { it.name == name }.maxByOrNull { it.at } ?: return null) to words
    }

    /** A reply put to him as a question, with the chat made exact; or why it can't be (ALWAYS_ASK, the seam). */
    fun asking(call: com.jarvis.app.reasoning.ToolCall): Pair<com.jarvis.app.reasoning.ToolCall?, String> {
        if (call.tool != "reply") return call to ""
        val who = call.args["who"].orEmpty()
        val (chat, words) =
            resolve(who, call.args["text"].orEmpty())
                ?: return null to "No chat from “${who.substringBefore(' ')}” has written to you today, sir, so there is no reply box to answer in."
        return call.copy(args = mapOf("who" to chat.name, "text" to words)) to "Send “$words” to ${chat.name} on ${appName(chat.app)}?"
    }

    /** Send [text] into [chat] through its own reply box. */
    fun send(context: Context, chat: Chat, text: String): Boolean =
        runCatching {
            val intent = Intent()
            RemoteInput.addResultsToIntent(arrayOf(chat.input), intent, Bundle().apply { putCharSequence(chat.input.resultKey, text) })
            chat.action.send(context, 0, intent)
        }.isSuccess
}
