package com.jarvis.app.brain

import java.time.ZonedDateTime

/**
 * Three ways her buzz feels, each with one meaning, so he knows which kind it is without looking (expression design,
 * 2026-11-17; Brian said yes to the channel reset the same day):
 *  - [GO]: get up and leave now. Three long pulses.
 *  - [HEADS_UP]: something to know. Two short taps, as before.
 *  - [DONE]: she did something for him. One soft tap.
 * Pure: the notifier maps the kind to its channel; Android fixes a channel's pattern when it is made.
 */
enum class Buzz(val pattern: LongArray) {
    GO(longArrayOf(0, 380, 160, 380, 160, 380)),
    HEADS_UP(longArrayOf(0, 120, 80, 120)),
    DONE(longArrayOf(0, 60)),
    ;

    companion object {
        /** How long before the leave time a heads-up already means "go". */
        const val GO_WINDOW_MIN = 10L

        fun of(iv: Intervention, now: ZonedDateTime): Buzz {
            val leave = iv.leaveAt
            val start = iv.startsAt
            // A trip to make now: from just before the leave time until the thing starts.
            if (leave != null && !now.isBefore(leave.minusMinutes(GO_WINDOW_MIN)) && (start == null || now.isBefore(start))) return GO
            // A change to his rhythm she already made, said so he knows: it asks nothing of him.
            if (iv.type == Intervention.TYPE_ADJUST) return DONE
            return HEADS_UP
        }
    }
}
