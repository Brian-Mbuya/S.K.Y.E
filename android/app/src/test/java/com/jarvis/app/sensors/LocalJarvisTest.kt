package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.LedgerRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's own brain: the same rules and gates as the Dell, pinned on the JVM. */
class LocalJarvisTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val noon = ZonedDateTime.of(2026, 9, 21, 12, 0, 0, 0, nairobi) // a Monday

    private fun situation(
        now: ZonedDateTime = noon,
        battery: BatteryReading? = null,
        drain: Double? = null,
        drainHistory: List<Double> = emptyList(),
        place: String? = null,
        screenOn: Boolean? = null,
        screenOnMinutes: Int? = null,
        slots: List<CachedSlot> = emptyList(),
        money: MoneySummary? = null,
    ) = Situation(now, battery, drain, drainHistory, emptyList(), place, screenOn, screenOnMinutes, slots, money)

    private fun spoke(action: String, at: ZonedDateTime, response: String? = null) =
        DecisionRow(id = "$action-${at.toEpochSecond()}", at = at.toInstant().toEpochMilli(), action = action, reasons = "", spoke = true, suppressedBy = null, urgent = false, response = response, synced = true)

    private fun ledger(vararg rows: Triple<ZonedDateTime, Double, String>): List<LedgerRow> =
        rows.mapIndexed { i, (at, amount, kind) ->
            LedgerRow("T$i", at.toInstant().toEpochMilli(), kind, if (kind == "receive") "in" else "out", amount, null, if (kind == "receive") 2000.0 else null, null, null, null)
        }

    @Test
    fun `a dying phone is said despite a money warning half an hour ago`() {
        val s = situation(battery = BatteryReading(noon.toInstant().toEpochMilli(), 3, false), drain = 24.0)
        val history = listOf(spoke("FINANCIAL_WARNING", noon.minusMinutes(30)))
        val d = LocalJarvis.decide(s, history)
        assertEquals("CHARGE_NOW", d.action)
        assertTrue(d.urgent)
        assertEquals("3% and not charging — about 7 min left", d.reasons[0])
        // but not again ten minutes later
        val again = LocalJarvis.decide(s.copy(now = noon.plusMinutes(10)), history + spoke("CHARGE_NOW", noon))
        assertEquals("DO_NOTHING", again.action)
        assertEquals("repeat_cooldown", again.suppressedBy)
    }

    @Test
    fun `with nags off an ordinary low battery waits for the cooldown`() {
        val s = situation(battery = BatteryReading(noon.toInstant().toEpochMilli(), 18, false)).copy(nagsEnabled = false)
        val d = LocalJarvis.decide(s, listOf(spoke("FINANCIAL_WARNING", noon.minusMinutes(30))))
        assertEquals("DO_NOTHING", d.action)
        assertEquals("cooldown", d.suppressedBy)
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s, emptyList()).action)
        // With nags on it is a nag: said, and said again in half an hour.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s.copy(nagsEnabled = true), listOf(spoke("FINANCIAL_WARNING", noon.minusMinutes(30)))).action)
    }

    @Test
    fun `each not-now in a row doubles a nag's wait, and a lower battery band starts it over`() {
        // 6 Oct, at home on 8 %: a charge nag every quarter-hour, each one dismissed.
        val at = noon.withHour(23).withMinute(13)
        fun s(min: Long, pct: Int) =
            situation(now = at.plusMinutes(min), battery = BatteryReading(at.plusMinutes(min).toInstant().toEpochMilli(), pct, false), place = "HOME").copy(knownSockets = listOf("HOME"))
        val dismissed = spoke("CHARGE_NOW", at, response = "dismissed").copy(reasons = "8% and not charging\nyou have charged at home before")
        // Unanswered, it keeps its own pace (15 min when urgent).
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(20, 8), listOf(dismissed.copy(response = null))).action)
        // Dismissed once: 30 min. Twice in a row: 60.
        assertEquals("nag_backoff", LocalJarvis.decide(s(20, 8), listOf(dismissed)).suppressedBy)
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(31, 8), listOf(dismissed)).action)
        val twice = listOf(dismissed.copy(id = "a", at = at.minusMinutes(30).toInstant().toEpochMilli()), dismissed)
        // Twice "not now" in six hours holds it even at home until a lower band (2026-12-01: ten charge nags in a day).
        assertEquals("dismissed_no_socket", LocalJarvis.decide(s(45, 8), twice).suppressedBy)
        // Down to 4 %: a new band, the nag is due again at its own pace.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(20, 4), listOf(dismissed)).action)
        // Never past two hours, and a stale run is a new episode.
        assertEquals(LocalJarvis.NAG_MAX_MIN, LocalJarvis.nagEvery(Candidate("SLEEP_NOW", 0.9, emptyList(), repeatMinutes = 15), 15, (1..6).map { spoke("SLEEP_NOW", at.minusMinutes(it * 10L), "dismissed") }, s(0, 50), at.toInstant().toEpochMilli()))
        assertEquals(15L, LocalJarvis.nagEvery(Candidate("SLEEP_NOW", 0.9, emptyList(), repeatMinutes = 15), 15, listOf(spoke("SLEEP_NOW", at.minusHours(7), "dismissed")), s(0, 50), at.toInstant().toEpochMilli()))
    }

    @Test
    fun `dismissals do not stop a nag but stop_this does`() {
        val s = situation(battery = BatteryReading(noon.toInstant().toEpochMilli(), 4, false))
        val dismissed = (1..3).map { spoke("CHARGE_NOW", noon.minusDays(it.toLong()), response = "dismissed") }
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s, dismissed).action)
        val stopped = listOf(spoke("CHARGE_NOW", noon.minusDays(2), response = "stop_this"))
        assertEquals("user_said_stop", LocalJarvis.decide(s, stopped).suppressedBy)
        // With nags off, three dismissals back an ordinary rule off.
        assertEquals("dismissed_repeatedly", LocalJarvis.decide(s.copy(nagsEnabled = false), dismissed).suppressedBy)
    }

    @Test
    fun `not now to a charge nag with no socket near holds it — until a socket, a lower band, or two hours`() {
        // 28 Sep, 17:27: 20 % in town, dismissed. Jarvis said it again every half hour till midnight.
        val at = noon.withHour(17).withMinute(27)
        // In town, so the line it said was the nearest socket — not "you have charged at home before".
        val dismissed = spoke("CHARGE_NOW", at, response = "dismissed").copy(reasons = "20% and not charging\nnearest socket you have used: home")
        fun s(min: Long, pct: Int, place: String?) =
            situation(now = at.plusMinutes(min), battery = BatteryReading(at.plusMinutes(min).toInstant().toEpochMilli(), pct, false), place = place).copy(knownSockets = listOf("HOME"))
        assertEquals("dismissed_no_socket", LocalJarvis.decide(s(35, 17, "TOWN"), listOf(dismissed)).suppressedBy)
        assertEquals("dismissed_no_socket", LocalJarvis.decide(s(35, 17, null), listOf(dismissed)).suppressedBy)
        // Home, where he charges: now.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(35, 17, "HOME"), listOf(dismissed)).action)
        // Under 10 %: one more, even away.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(70, 9, "TOWN"), listOf(dismissed)).action)
        // Two hours on: again.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(125, 16, "TOWN"), listOf(dismissed)).action)
        // Unanswered (not dismissed): the nag keeps its own half-hour repeat.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s(35, 17, "TOWN"), listOf(dismissed.copy(response = null))).action)
    }

    @Test
    fun `quiet hours hold for ordinary things and not for a dying phone`() {
        val late = noon.withHour(23).withMinute(30)
        val ordinary = situation(now = late, screenOn = true, screenOnMinutes = 150)
        assertEquals("quiet_hours", LocalJarvis.decide(ordinary, emptyList()).suppressedBy)
        val dying = situation(now = late, battery = BatteryReading(late.toInstant().toEpochMilli(), 2, false))
        assertEquals("CHARGE_NOW", LocalJarvis.decide(dying, emptyList()).action)
    }

    @Test
    fun `unusual drain needs a week to compare against`() {
        val b = BatteryReading(noon.toInstant().toEpochMilli(), 60, false)
        val thin = situation(battery = b, drain = 12.0, drainHistory = listOf(5.0, 5.0))
        assertEquals("DO_NOTHING", LocalJarvis.decide(thin, emptyList()).action)
        val enough = situation(battery = b, drain = 12.0, drainHistory = listOf(4.0, 5.0, 5.0, 6.0, 5.0))
        val d = LocalJarvis.decide(enough, emptyList())
        assertEquals("UNUSUAL_DRAIN", d.action)
        assertEquals("12%/hr today against your 5%/hr usual", d.reasons[0])
    }

    @Test
    fun `money he does not have is a warning — the budget pace is an intervention, not a nudge`() {
        val evening = noon.withHour(20)
        val broke = Money.summary(listOf(LedgerRow("T0", evening.minusHours(1).toInstant().toEpochMilli(), "send", "out", 50.0, null, 120.0, null, null, null)), evening, Budgets())
        assertEquals("FINANCIAL_WARNING", LocalJarvis.decide(situation(now = evening, money = broke), emptyList()).action)
        val over = Money.summary(ledger(Triple(evening.minusHours(2), 180.0, "send")), evening, Budgets())
        assertTrue(over.today.over)
        assertEquals("DO_NOTHING", LocalJarvis.decide(situation(now = evening, money = over), emptyList()).action)
    }

    @Test
    fun `a large one-off is named and kept out of the budget`() {
        // Monday morning: the same week (the budget week starts on Sunday).
        val fees = ledger(Triple(noon.minusHours(3), 19000.0, "paybill"), Triple(noon.minusHours(1), 50.0, "airtime"))
        val money = Money.summary(fees, noon, Budgets())
        assertEquals(50.0, money.today.spentKes, 0.001)
        assertEquals(50.0, money.week.spentKes, 0.001)
        assertEquals(1, money.oneOffs.size)
        assertEquals(19000.0, money.oneOffs[0].third, 0.001)
    }

    @Test
    fun `the position is what is left after fuliza`() {
        val rows =
            listOf(
                LedgerRow("A", noon.minusHours(3).toInstant().toEpochMilli(), "airtime", "out", 30.0, null, 195.4, null, null, "Safaricom"),
                LedgerRow("B", noon.minusHours(2).toInstant().toEpochMilli(), "fuliza", "out", 36.6, 0.37, 0.0, 36.97, "2026-10-20", "Fuliza"),
                LedgerRow("C", noon.minusHours(1).toInstant().toEpochMilli(), "receive", "in", 500.0, null, 500.0, null, null, "KCB"),
                LedgerRow("D", noon.minusMinutes(50).toInstant().toEpochMilli(), "fuliza_repay", "out", 36.97, null, 463.03, 0.0, null, "Fuliza"),
            )
        val p = Money.position(rows)
        assertEquals(463.03, p.effectiveKes!!, 0.001)
        assertEquals(0.0, p.fulizaOutstandingKes, 0.001)
        assertNull(LocalJarvis.decide(situation(money = Money.summary(rows, noon, Budgets())), emptyList()).let { if (it.action == "DO_NOTHING") null else it.action })
    }

    @Test
    fun `a bedtime nag from 01-28 is not a card at 09-06`() {
        val said = ZonedDateTime.of(2026, 9, 23, 1, 28, 0, 0, nairobi).toInstant().toEpochMilli()
        val morning = ZonedDateTime.of(2026, 9, 23, 9, 6, 0, 0, nairobi).toInstant().toEpochMilli()
        assertFalse(LocalJarvis.alertFresh("SLEEP_NOW", said, morning))
        // While it is being re-said every quarter hour, it is still true.
        assertTrue(LocalJarvis.alertFresh("SLEEP_NOW", said, said + 14 * 60_000L))
        // A money fact holds for the day.
        assertTrue(LocalJarvis.alertFresh("FINANCIAL_WARNING", said, said + 6 * 60 * 60_000L))
    }

    // Monday's classes (weekday 0), for the day he is about to leave for.
    private fun monday(code: String, start: String, end: String) = CachedSlot("s-$code", "c", code, code, 0, start, end, "SRP B01A", "Africa/Nairobi")

    @Test
    fun `leaving within the hour without enough battery for the day is said while the charger is near`() {
        val at = noon.withHour(13).withMinute(10)
        val s =
            situation(
                now = at, battery = BatteryReading(at.toInstant().toEpochMilli(), 60, false), drainHistory = listOf(8.0, 9.0, 7.0, 8.0, 8.5), place = "HOSTEL",
                slots = listOf(monday("COSC 464", "14:00", "16:00"), monday("COSC 472", "17:00", "20:00")),
            ).copy(knownSockets = listOf("HOSTEL"), leaveAt = at.withHour(13).withMinute(40))
        val d = LocalJarvis.decide(s, emptyList())
        assertEquals("CHARGE_BEFORE_LEAVING", d.action)
        // His usual 8 %/hr from 13:10 to 20:00: about 5 % when the last class ends.
        assertEquals("60% now — at your usual 8%/hr about 5% by 20:00, when your last class ends", d.reasons[0])
        assertEquals("you leave at 13:40; the charger is here", d.reasons[1])
        // Enough for the day, no drain history, no charger here, too early, or already charging: nothing.
        val battery = s.battery!!
        assertFalse(LocalJarvis.propose(s.copy(battery = battery.copy(pct = 100))).any { it.action == "CHARGE_BEFORE_LEAVING" })
        assertFalse(LocalJarvis.propose(s.copy(drainHistory = listOf(8.0, 8.0))).any { it.action == "CHARGE_BEFORE_LEAVING" })
        assertFalse(LocalJarvis.propose(s.copy(place = "LIBRARY")).any { it.action == "CHARGE_BEFORE_LEAVING" })
        assertFalse(LocalJarvis.propose(s.copy(leaveAt = at.withHour(15))).any { it.action == "CHARGE_BEFORE_LEAVING" })
        assertFalse(LocalJarvis.propose(s.copy(battery = battery.copy(charging = true))).any { it.action == "CHARGE_BEFORE_LEAVING" })
        // Already low is CHARGE_NOW's to say, not this.
        assertEquals("CHARGE_NOW", LocalJarvis.decide(s.copy(battery = battery.copy(pct = 18)), emptyList()).action)
    }

    @Test
    fun `a CAT two days off with no revision seen lately is said in the afternoon`() {
        val at = noon.withHour(17) // Monday 17:00
        val today = at.toLocalDate()
        val cat = today.plusDays(2).atTime(10, 0) to "COSC 472 CAT" // Wednesday
        val judged = listOf(today.minusDays(3) to false, today.minusDays(2) to false, today.minusDays(1) to false)
        val s = situation(now = at).copy(assessments = listOf(cat), revisionDays = judged)
        val c = LocalJarvis.propose(s).single { it.action == "CAT_AT_RISK" }
        assertEquals(listOf("COSC 472 CAT Wednesday at 10:00", "no revision seen on the last 3 days it was planned (study apps or the library)"), c.reasons)
        assertEquals("CAT_AT_RISK", LocalJarvis.decide(s, emptyList()).action)
        fun silent(x: Situation) = LocalJarvis.propose(x).none { it.action == "CAT_AT_RISK" }
        // A sitting seen on one of those days, or already today: nothing to say.
        assertTrue(silent(s.copy(revisionDays = judged.mapIndexed { i, (d, _) -> d to (i == 1) })))
        assertTrue(silent(s.copy(revisionSeenToday = true)))
        // One judged day is too little for the phone to have seen anything: silence, not a guess.
        assertTrue(silent(s.copy(revisionDays = judged.takeLast(1))))
        // An assignment is not revised for; a CAT today, or a week off, is not this.
        assertTrue(silent(s.copy(assessments = listOf(cat.first to "COSC 472 Assignment"))))
        assertTrue(silent(s.copy(assessments = listOf(today.atTime(18, 0) to "COSC 472 CAT"))))
        assertTrue(silent(s.copy(assessments = listOf(today.plusDays(6).atTime(10, 0) to "COSC 472 CAT"))))
        // Only while the evening can still be planned.
        assertTrue(silent(s.copy(now = at.withHour(10))))
        assertTrue(silent(s.copy(now = at.withHour(21))))
        assertEquals(
            "COSC 461 Exam tomorrow at 09:00",
            LocalJarvis.propose(s.copy(assessments = listOf(today.plusDays(1).atTime(9, 0) to "COSC 461 Exam"))).single { it.action == "CAT_AT_RISK" }.reasons[0],
        )
    }
}
