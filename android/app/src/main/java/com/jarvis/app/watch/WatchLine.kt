package com.jarvis.app.watch

import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Headlines
import java.time.format.DateTimeFormatter

/**
 * What the wrist says, in words that fit it (pure: pinned on the JVM).
 *
 * The music screen has two lines, forty characters each; a notification is a
 * glance. Both are read off the same [JarvisContext] as the home screen, so the
 * watch can never disagree with the phone.
 */
object WatchLine {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    /** At or under this, the phone's battery joins the wrist's status line. */
    const val LOW_PHONE_PCT = 20

    /** (track, artist) for the music screen: the next thing, and what it asks of him. */
    fun status(ctx: JarvisContext): Pair<String, String> {
        ctx.classIntervention?.takeIf { it.speaks }?.let { iv ->
            return iv.title.take(40) to listOfNotNull(iv.eventId, iv.startsAt?.format(CLOCK), iv.destination).joinToString(" · ").take(40)
        }
        val card = card(ctx) ?: return "Nothing planned" to "JARVIS"
        val track = listOf(card.title, card.whenText).filter { it.isNotBlank() }.joinToString(" · ").take(40)
        val leave = ctx.nextClass?.takeIf { card.kind == Commitment.Kind.CLASS && it.code == card.title }?.leaveAt?.takeIf { it.isAfter(ctx.now) }
        // A dying phone is worth the wrist's second line more than anything but the leave time.
        val phone = ctx.battery?.takeIf { !it.charging && it.pct <= LOW_PHONE_PCT }?.let { " · phone ${it.pct}%" }.orEmpty()
        val artist =
            when {
                leave != null -> "JARVIS · leave ${leave.format(CLOCK)}$phone"
                phone.isNotEmpty() -> "JARVIS$phone"
                card.meta.isNotBlank() && card.kind != Commitment.Kind.REMINDER -> "JARVIS · ${card.meta}"
                else -> "JARVIS"
            }
        return track to artist.take(40)
    }

    /**
     * (title, text) for the live line in the shade and on the lock screen: the
     * alert when one is speaking, else the next thing and what it asks of him.
     */
    fun hud(ctx: JarvisContext): Pair<String, String> {
        ctx.classIntervention?.takeIf { it.speaks }?.let { iv -> return iv.title to iv.body }
        val card = card(ctx) ?: return "Nothing planned" to "Jarvis is keeping an eye on the time, the place and the groups."
        val title = listOf(card.title, card.whenText).filter { it.isNotBlank() }.joinToString(" · ")
        val leave = ctx.nextClass?.takeIf { card.kind == Commitment.Kind.CLASS && it.code == card.title }?.leaveAt?.takeIf { it.isAfter(ctx.now) }
        val text =
            listOfNotNull(
                leave?.let { "leave ${it.format(CLOCK)}" },
                card.meta.takeIf { it.isNotBlank() && card.kind != Commitment.Kind.REMINDER },
                card.consequence.takeIf { it.isNotBlank() && leave == null },
            ).joinToString(" · ")
        return title to text.ifBlank { "Nothing else asked of you." }
    }

    /** "What's next?" — the answer to the find-my-phone button, one breath long. */
    fun whatsNext(ctx: JarvisContext): String {
        val card = card(ctx) ?: return "Nothing planned. Tell Jarvis on the phone."
        val head = if (card.live) "Now: ${card.title}, ${card.whenText}." else "Next: ${card.title} ${card.whenText}."
        return listOf(head, card.meta.takeIf { it.isNotBlank() && card.kind == Commitment.Kind.CLASS }?.let { "$it." }, card.consequence.takeIf { it.isNotBlank() })
            .filterNotNull()
            .joinToString(" ")
            .take(150)
    }

    private fun card(ctx: JarvisContext) =
        runCatching {
            val commitments = Headlines.upcoming(ctx.slots, ctx.reminders, ctx.deadlines, ctx.now, ctx.routine, ctx.place, ctx.changes, ctx.plan)
            Headlines.nextUp(commitments, ctx.now, ctx.place, ctx.nextClass?.leaveAt)
        }.getOrNull()?.takeIf { it.kind != null || it.live }
}
