package com.jarvis.app.brain

import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What a Jarvis watch face says, as plain values (2026-09-24, §17 step 1).
 * The Watch 5 Max's custom face is a 240 × 296 background the watch draws its
 * own clock over (the layout reply 0x39 carries the size); the middle band is
 * left clear for those digits. The renderer paints this model; the model is
 * read off the same [JarvisContext] as the home screen, the shade and the
 * music-screen status line, so the wrist never disagrees with the phone.
 */
data class FaceModel(
    /** "JARVIS · TUE 06". */
    val kicker: String,
    /** "PHONE 64%", "PHONE 14% · CHARGE". */
    val status: String,
    /** The phone is low, or something is live: the coral dot and a warm status. */
    val alert: Boolean,
    /** "COSC 464", or the live alert's title. */
    val nextTitle: String,
    /** "16:00 · SRP B01A". */
    val nextDetail: String,
    /** "LEAVE 15:40", when there is a trip to make. */
    val leave: String?,
    /** How much of the waking day has gone, 0–1: the arc along the bottom. */
    val dayProgress: Double,
    /** One quiet line at the foot: today's spend, or what usually comes next. */
    val footer: String,
)

object WatchFace {
    const val WIDTH = 240
    const val HEIGHT = 296

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE dd", Locale.ENGLISH)
    private val WHEN = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

    fun model(ctx: JarvisContext): FaceModel {
        val now = ctx.now
        val live = ctx.interventions.filter { it.speaks && it.type != Intervention.TYPE_BRIEF }.maxByOrNull { it.urgency.ordinal * 10 + it.level }
        // The same lead as the home screen, the wrist and the widget (Headlines.lead): until
        // 2026-09-24 the face chose its own — the next class or nothing — and missed the gym.
        val lead = runCatching { com.jarvis.app.ui.Headlines.lead(com.jarvis.app.ui.Headlines.upcoming(ctx), now) }.getOrNull()
        val cls = ctx.nextClass?.takeIf { it.end.isAfter(now) && lead?.kind == com.jarvis.app.ui.Commitment.Kind.CLASS && lead.title == it.code }
        val battery = ctx.battery
        val low = battery != null && !battery.charging && battery.pct <= 20
        val status =
            when {
                battery == null -> "PHONE —"
                low -> "PHONE ${battery.pct}% · CHARGE"
                battery.charging -> "PHONE ${battery.pct}% +"
                else -> "PHONE ${battery.pct}%"
            }
        val (title, detail) =
            when {
                live != null -> live.title to live.body
                // Absolute times: the face is a picture redrawn each tick, so "in 20 min" would go stale.
                lead != null -> {
                    val at =
                        when {
                            lead.isLive(now) -> lead.end?.let { "until ${it.format(CLOCK)}" }
                            lead.start.toLocalDate() != now.toLocalDate() -> lead.start.format(WHEN)
                            else -> lead.start.format(CLOCK)
                        }
                    val title = if (lead.kind == com.jarvis.app.ui.Commitment.Kind.REMINDER) "“${lead.title}”" else lead.title
                    title to listOfNotNull(at, lead.venue?.replace('_', ' ')).joinToString(" · ")
                }
                else -> "Nothing planned" to "Jarvis is watching the day"
            }
        val leave = cls?.takeIf { it.state in setOf(ClassState.UPCOMING, ClassState.PREPARE, ClassState.LEAVE_NOW) && it.leaveAt.isAfter(now) }?.let { "LEAVE ${it.leaveAt.format(CLOCK)}" }
        val wake = ctx.wake ?: java.time.LocalTime.of(6, 0)
        val bed = ctx.bedtime ?: java.time.LocalTime.of(23, 0)
        val span = java.time.Duration.between(wake, bed).toMinutes().let { if (it <= 0) it + 24 * 60 else it }.toDouble()
        val gone = java.time.Duration.between(wake, now.toLocalTime()).toMinutes().let { if (it < 0) it + 24 * 60 else it }.toDouble()
        val footer =
            ctx.money?.let { m -> "TODAY KSh ${m.today.spentKes.toInt()} / ${m.today.budgetKes.toInt()}" }
                ?: ctx.nextActivity?.takeIf { it.confidence >= 0.6 }?.let { "NEXT, USUALLY: ${it.token.lowercase().replace("travel→", "to ")}" }
                ?: ""
        return FaceModel(
            kicker = "JARVIS · ${now.format(DAY).uppercase()}",
            status = status,
            alert = low || (live != null && live.urgency >= Urgency.HIGH),
            nextTitle = title.take(22),
            nextDetail = detail.take(34),
            leave = leave,
            dayProgress = (gone / span).coerceIn(0.0, 1.0),
            footer = footer.take(30),
        )
    }
}
