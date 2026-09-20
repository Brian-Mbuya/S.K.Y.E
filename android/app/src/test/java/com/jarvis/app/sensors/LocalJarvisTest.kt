package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.DecisionRow
import com.jarvis.app.data.local.LedgerRow
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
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
    fun `quiet hours hold for ordinary things and not for a dying phone`() {
        val late = noon.withHour(23).withMinute(30)
        val ordinary = situation(now = late, screenOn = true, screenOnMinutes = 150)
        assertEquals("quiet_hours", LocalJarvis.decide(ordinary, emptyList()).suppressedBy)
        val dying = situation(now = late, battery = BatteryReading(late.toInstant().toEpochMilli(), 2, false))
        assertEquals("CHARGE_NOW", LocalJarvis.decide(dying, emptyList()).action)
    }

    @Test
    fun `leaving for class needs the place and the timetable`() {
        val slot = CachedSlot("s", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi")
        val away = situation(now = noon.withMinute(30), place = "HOSTEL", slots = listOf(slot))
        val d = LocalJarvis.decide(away, emptyList())
        assertEquals("LEAVE_FOR_CLASS", d.action)
        assertEquals("COSC 434 starts in 30 min", d.reasons[0])
        assertEquals("DO_NOTHING", LocalJarvis.decide(away.copy(place = "CAMPUS"), emptyList()).action)
        assertEquals("DO_NOTHING", LocalJarvis.decide(away.copy(place = null), emptyList()).action)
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
    fun `spending on course to overstep the day is warned about early`() {
        // 100 of 150 by 10:00 — 42 % of the day gone, on course for 240.
        val ten = noon.withHour(10)
        val rows = ledger(Triple(ten.minusHours(1), 60.0, "buygoods"), Triple(ten.minusMinutes(20), 40.0, "send"))
        val money = Money.summary(rows, ten, Budgets())
        assertTrue(money.today.onCourseToOverstep)
        val d = LocalJarvis.decide(situation(now = ten, money = money), emptyList())
        assertEquals("FINANCIAL_WARNING", d.action)
        assertTrue(d.reasons[0], d.reasons[0].startsWith("KSh 100 out by 10:00 — at this rate KSh 240 today"))
    }

    @Test
    fun `over the day says so and a quiet day says nothing`() {
        val evening = noon.withHour(20)
        val over = Money.summary(ledger(Triple(evening.minusHours(2), 180.0, "send")), evening, Budgets())
        assertTrue(over.today.over)
        assertEquals("KSh 180 out today — over the KSh 150 a day", LocalJarvis.decide(situation(now = evening, money = over), emptyList()).reasons[0])
        val fine = Money.summary(ledger(Triple(evening.minusHours(2), 60.0, "send")), evening, Budgets())
        assertEquals("DO_NOTHING", LocalJarvis.decide(situation(now = evening, money = fine), emptyList()).action)
    }

    @Test
    fun `a large one-off is named and kept out of the budget`() {
        val fees = ledger(Triple(noon.minusDays(2), 19000.0, "paybill"), Triple(noon.minusHours(1), 50.0, "airtime"))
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
}
