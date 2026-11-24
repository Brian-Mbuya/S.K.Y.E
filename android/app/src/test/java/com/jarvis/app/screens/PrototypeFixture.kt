package com.jarvis.app.screens

import androidx.compose.runtime.Composable
import com.jarvis.app.brain.ExerciseLine
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.MoneyPlan
import com.jarvis.app.ui.Body
import com.jarvis.app.ui.BodyDay
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Row
import com.jarvis.app.ui.skye.DockActions
import com.jarvis.app.ui.skye.MoneyView
import com.jarvis.app.ui.skye.PageInsets
import com.jarvis.app.ui.skye.SkyeHome
import com.jarvis.app.ui.skye.SkyeTasks
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The prototype's world (v3 A1), test source only, never in a release: Thursday 19 November 12:26 at the hostel,
 * 27° and rain, COSC 435 at 13:00 in BSL303 (leave 12:48), 7h 11m of sleep, 2,140 steps, the gym's Upper A at 16:45,
 * and a week of M-Pesa that adds up to 1,760 of a 2,600 weekly plan. Every value is read off the boards'
 * renderVals(); the screens compute their words from these inputs through the same code real data takes (MoneyView.of
 * runs on the ledger rows, the deadline words come from DueLabel).
 */
object PrototypeFixture {
    val zone: ZoneId = ZoneId.of("Africa/Nairobi")
    val now: ZonedDateTime = ZonedDateTime.of(2026, 11, 19, 12, 26, 0, 0, zone)

    private fun at(h: Int, m: Int, day: LocalDate = now.toLocalDate()) = day.atTime(h, m).atZone(zone)

    private val gym =
        listOf("Bench press" to "3 × 10", "Bent-over row" to "3 × 10", "Shoulder press" to "3 × 10", "Pull-ups" to "3 × 8", "Bicep curl" to "3 × 12", "Tricep dips" to "3 × 12")
            .mapIndexed { i, (n, r) -> ExerciseLine(i, n, r, done = i == 0, skipped = false, current = i == 1) }

    val state =
        HomeUiState(
            clock = "12:26",
            today =
                listOf(
                    Row(id = "c1", time = "13:00", title = "COSC 435", meta = "BSL303", pill = "", fixed = true, at = at(13, 0), end = at(16, 0), classId = "class:COSC 435", classUnit = "COSC 435", where = "BSL303"),
                    Row(id = "g1", time = "16:45", title = "Gym · Upper A", meta = "", pill = "", fixed = true, at = at(16, 45), routine = true, exercises = gym, progress = "1/6"),
                    Row(id = "s1", time = "21:15", title = "Supper", meta = "", pill = "", fixed = true, at = at(21, 15), routine = true),
                    // Tasks › TO DO and ANYTIME (board Tasks: two due today, one undated, one tied to a place).
                    Row(id = "t1", time = "13:00", title = "COSC 435 — print lab notes", meta = "", pill = "", fixed = false, at = at(13, 0), taskId = "t1"),
                    Row(id = "t2", time = "", title = "Send GDG slides", meta = "", pill = "", fixed = false, at = at(0, 0), taskId = "t2"),
                    Row(id = "t3", time = "", title = "COSC 482 — group work", meta = "", pill = "", fixed = false, at = null, taskId = "t3"),
                    Row(id = "t4", time = "", title = "Buy a charger", meta = "", pill = "", fixed = false, at = null, taskId = "t4", where = "Naivas"),
                ),
            collision =
                com.jarvis.app.brain.Collisions.Collision(
                    "collide:overlap:proto", com.jarvis.app.brain.Collisions.Kind.OVERLAP, 2, at(19, 0), "Two events clash at 19:00",
                    "Thu 19 Nov: They GRADUATED with impact 19:00–21:00, Join us this fellowship 19:00–21:00. You can't be at both.",
                    aTitle = "They GRADUATED with impact", bTitle = "Join us this fellowship", aKey = "calendar:1:1", bKey = "calendar:2:1",
                ),
            leaveAt = "12:48",
            leaveFor = "COSC 435",
            leaveWalk = 12,
            body =
                Body(
                    steps = 2140,
                    stepsGoal = 6000,
                    sitting = 58,
                    sleepBed = "02:34",
                    sleepWake = "09:48",
                    slept = "7h11",
                    sleepVerdict = "Rested, but slept late",
                    watchLinked = true,
                    watchSyncedMinutes = 3,
                    watchBattery = 64,
                    heartRate = 78,
                    // The board's day: 52–128, resting 58 (Body renderVals' hr list, one reading every 50 minutes to 12:26).
                    pulseDay = listOf(62, 58, 56, 55, 57, 60, 74, 88, 96, 84, 92, 128, 110, 86, 80, 78).mapIndexed { i, v -> i * 49 to v },
                    usualBed = "00:40",
                    place = "Hostel",
                    temp = "27°",
                    skyKind = "rain",
                    rainToday = 80,
                    week = (6 downTo 0).map { back -> BodyDay(now.toLocalDate().minusDays(back.toLong()), listOf(440, 510, 430, 410, 390, 425, 431)[6 - back], listOf(3900, 5600, 2700, 5000, 4200, 3300, 2140)[6 - back]) },
                ),
        )

    /** A week of M-Pesa that comes to 1,760 spent by Thursday, a 300 loan, 1,240 on M-Pesa and 500 saved. */
    private val ledger: List<LedgerRow> by lazy {
        val mon = LocalDate.of(2026, 11, 16)
        fun row(code: String, day: LocalDate, h: Int, kind: String, dir: String, kes: Double, who: String?, bal: Double? = null, loan: Double? = null) =
            LedgerRow(code, day.atTime(h, 0).atZone(zone).toInstant().toEpochMilli(), kind, dir, kes, null, bal, loan, null, who)
        listOf(
            row("A1", mon, 12, "till", "out", 320.0, "Naivas"),
            row("A2", mon, 13, "till", "out", 410.0, "Campus cafeteria"),
            row("A3", mon.plusDays(1), 18, "paybill", "out", 450.0, "Safaricom"),
            row("A4", mon.plusDays(2), 19, "till", "out", 300.0, "Naivas"),
            row("A5", mon.plusDays(2), 20, "mshwari", "out", 500.0, "M-Shwari"),
            row("A6", mon.plusDays(3), 9, "till", "out", 100.0, "Boda ride"),
            row("A7", mon.plusDays(3), 12, "till", "out", 180.0, "Campus cafeteria", bal = 1240.0, loan = 300.0),
        )
    }

    val plan = MoneyPlan(MoneyPlan.Period.WEEK, 2600, chosen = true)

    val money: MoneyView by lazy { MoneyView.of(ledger, Budgets(), now, plan = plan) }

    @Composable
    fun home(insets: PageInsets) =
        SkyeHome(state, money, com.jarvis.app.ui.collisionEntry(state, emptySet(), {}, androidx.compose.ui.platform.LocalContext.current) + com.jarvis.app.ui.moneyHeadsUp(money, now, androidx.compose.ui.platform.LocalContext.current) {}, null, now, {}, {}, {}, {}, {}, {}, insets, DockActions(emptyList(), {}, {}, {}))

    @Composable
    fun tasks(insets: PageInsets) =
        SkyeTasks(state, now, insets, {}, {}, {}, emptySet(), { _, _ -> }, { _, _ -> }, {}, {}, {})
}

/** Home with only the money heads-up showing: the clash already answered (reference Main__11 starts there). */
@Composable
fun PrototypeFixture.homeMoney(insets: PageInsets) =
    SkyeHome(state, money, com.jarvis.app.ui.moneyHeadsUp(money, now, androidx.compose.ui.platform.LocalContext.current) {}, null, now, {}, {}, {}, {}, {}, {}, insets, DockActions(emptyList(), {}, {}, {}))
