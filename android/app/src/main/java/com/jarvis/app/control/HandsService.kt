package com.jarvis.app.control

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Jarvis's hands on the phone (2026-10-11; Brian approved the Accessibility service on 10-10, reversing
 * ADR 0007's "never"). He says or types it: "go back", "tap send", "type I'm on my way", "scroll down",
 * "read the screen", "take a screenshot", "lock the phone". Nothing here runs on its own: every act is one
 * he asked for, through the executor, and a model may only propose the ones that press or type. Off until
 * he turns it on in the phone's Accessibility settings.
 */
class HandsService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = WeakReference(this)
    }

    // --- what he sends in WhatsApp (2026-10-27, Brian: "Yes to both") ------------------------------------------------
    // Skye heard only what others sent (notifications), so a plan he made himself ("I'll pass by at 9am for breakfast")
    // never reached it. In WhatsApp only, the text in the message box is remembered while he types, and when he taps
    // send it is kept on the phone as his line in that chat, for the plan reader. Nothing else is kept; nothing leaves.

    private var draft: String = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.packageName?.toString() != WHATSAPP) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (e.className?.toString()?.contains("EditText") == true) draft = e.text.joinToString("").trim()
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val sent = draft
                if (sent.isBlank() || !isSend(e)) return
                draft = ""
                val chat = chatTitle() ?: return
                val app = applicationContext as? com.jarvis.app.JarvisApp ?: return
                app.container.scope.launch { runCatching { com.jarvis.app.brain.MessageIntake.heardMine(app, chat, sent, System.currentTimeMillis(), WHATSAPP) } }
            }
        }
    }

    /** The send button, by what it is (its words), with WhatsApp's id only as a hint. */
    private fun isSend(e: AccessibilityEvent): Boolean {
        val desc = (e.contentDescription ?: e.text.joinToString(" ")).toString().lowercase(Locale.ROOT)
        val id = runCatching { e.source?.viewIdResourceName }.getOrNull().orEmpty()
        val hit = desc == "send" || desc.startsWith("send") || id.endsWith(":id/send")
        if (!hit && id.contains("send")) android.util.Log.w("jarvis.hands", "a send-like button did not match: $id / $desc")
        return hit
    }

    /** The open chat's name, from the conversation header. */
    private fun chatTitle(): String? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val byId = root.findAccessibilityNodeInfosByViewId("$WHATSAPP:id/conversation_contact_name").firstOrNull()?.text?.toString()
        if (!byId.isNullOrBlank()) return byId
        android.util.Log.w("jarvis.hands", "WhatsApp's chat header did not match by id")
        return null
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        super.onDestroy()
    }

    /** The phone's own buttons: back, home, recents, the shade, quick settings, lock, screenshot. */
    fun global(key: String): Boolean {
        val action =
            when (key) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                "recents" -> GLOBAL_ACTION_RECENTS
                "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                "lock" -> GLOBAL_ACTION_LOCK_SCREEN
                "screenshot" -> GLOBAL_ACTION_TAKE_SCREENSHOT
                else -> return false
            }
        return performGlobalAction(action)
    }

    /** Press what is labelled [label] on the screen; what was pressed, or null when nothing matches. */
    fun tap(label: String): String? {
        val root = rootInActiveWindow ?: return null
        val nodes = Screen.nodes(root).filter { it.isVisibleToUser }
        val named = nodes.map { it to Screen.label(it) }.filter { it.second.isNotBlank() }
        val pick = Screen.best(label, named.map { it.second }) ?: return null
        val node = named.first { it.second == pick }.first
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        val done = (n ?: node).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return if (done) pick else null
    }

    /** Write [text] into the field with the cursor, or the first one on the screen. */
    fun type(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: Screen.nodes(root).firstOrNull { it.isEditable && it.isVisibleToUser } ?: return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Scroll the biggest scrolling thing on the screen. */
    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val area = Screen.nodes(root).filter { it.isScrollable && it.isVisibleToUser }.maxByOrNull { Screen.area(it) } ?: return false
        return area.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    /** The words on the screen, top to bottom, and the app showing them. */
    fun read(): Pair<String, List<String>>? {
        val root = rootInActiveWindow ?: return null
        val app = root.packageName?.toString().orEmpty()
        val lines = Screen.nodes(root).filter { it.isVisibleToUser }.map { Screen.label(it) }.filter { it.isNotBlank() }
        return app to Screen.tidy(lines)
    }

    companion object {
        const val WHATSAPP = "com.whatsapp"

        @Volatile private var instance: WeakReference<HandsService>? = null

        /** The service, when he has turned it on and Android has it running. */
        fun live(): HandsService? = instance?.get()

        /** Is it switched on in the phone's Accessibility settings? (It may still be starting.) */
        fun enabled(context: Context): Boolean {
            val me = ComponentName(context, HandsService::class.java).flattenToString()
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return on.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}

/** Reading a screen's tree: pure enough to test. */
object Screen {
    fun nodes(root: AccessibilityNodeInfo, max: Int = 600): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty() && out.size < max) {
            val n = queue.removeFirst()
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return out
    }

    fun label(n: AccessibilityNodeInfo): String = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()

    fun area(n: AccessibilityNodeInfo): Int {
        val r = android.graphics.Rect()
        n.getBoundsInScreen(r)
        return r.width() * r.height()
    }

    /**
     * The label on the screen he meant: the same words, then one that starts with them, then one containing
     * them (shortest first: "send" is the Send button, not a message that mentions sending), then a near spelling.
     */
    fun best(said: String, labels: List<String>): String? {
        val q = said.lowercase(Locale.ROOT).trim().removeSuffix(" button").trim()
        if (q.isEmpty()) return null
        val distinct = labels.distinct()
        distinct.firstOrNull { it.lowercase(Locale.ROOT) == q }?.let { return it }
        distinct.filter { it.lowercase(Locale.ROOT).startsWith(q) }.minByOrNull { it.length }?.let { return it }
        distinct.filter { it.lowercase(Locale.ROOT).contains(q) && it.length <= q.length * 4 }.minByOrNull { it.length }?.let { return it }
        return com.jarvis.app.capture.Commands.bestMatch(q, distinct.filter { it.length <= 40 })
    }

    /** What is worth saying: each line once, no lone symbols, at most 40. */
    fun tidy(lines: List<String>): List<String> =
        lines.map { it.replace(Regex("""\s+"""), " ").trim() }.filter { it.length > 1 && it.any(Char::isLetterOrDigit) }.distinct().take(40)
}
