package com.jarvis.app.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jarvis.app.brain.BlockWeek
import com.jarvis.app.brain.ClassWeek
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.MoneyWeek
import com.jarvis.app.brain.SleepWeek
import com.jarvis.app.brain.WeekReview
import com.jarvis.app.brain.WeeklyReview
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.ui.Alert
import com.jarvis.app.ui.Commitment
import com.jarvis.app.ui.Heard
import com.jarvis.app.ui.HomeActions
import com.jarvis.app.ui.HomeContent
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.NextUp
import com.jarvis.app.ui.PlaceTile
import com.jarvis.app.ui.Ring
import com.jarvis.app.ui.Row
import com.jarvis.app.ui.SystemItem
import com.jarvis.app.ui.WatchTile
import com.jarvis.app.ui.WeekCard
import com.jarvis.app.ui.theme.JarvisTheme
import com.jarvis.app.watch.WatchFaceRenderer
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The launcher's screens, drawn on the JVM (2026-09-25) — pictures, not checks.
 *
 * The container this app is built in has no device and no emulator; these
 * render the real Compose UI ([HomeContent]) with sample states under
 * Robolectric so the design can be seen: the Screens workflow runs them
 * (`-Pscreens`) and keeps the PNGs in `docs/design/screens/`. The states are
 * samples in his shapes (his unit codes and rooms), not his data.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", application = android.app.Application::class)
class ScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val out = File(System.getProperty("jarvis.screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun save(name: String, bitmap: Bitmap) {
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * The clock is left to run: Compose holds an infinite animation (the ring's
     * breath) at its start in a test, so the picture is still anyway — and a
     * frozen clock never lets a frame be drawn.
     */
    private fun render(name: String, state: HomeUiState, systems: List<SystemItem> = emptyList(), before: () -> Unit = {}) {
        compose.setContent { JarvisTheme { HomeContent(state, systems, HomeActions()) } }
        compose.waitForIdle()
        before()
        compose.waitForIdle()
        save(name, draw(compose.activity.window.decorView))
    }

    /**
     * The window drawn straight onto a bitmap. Compose's own captureToImage waits
     * for a frame-commit callback that Robolectric never sends (compose-ui-test
     * 1.7; later versions skip the wait under Robolectric) and times out.
     */
    private fun draw(view: View): Bitmap {
        if (view.width == 0 || view.height == 0) {
            val metrics = view.resources.displayMetrics
            view.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private val classSoon =
        HomeUiState(
            clock = "15:22",
            kicker = "TUE 06 OCT · HOSTEL · GETTING READY",
            battery = com.jarvis.app.sensors.BatteryReading(0, 60, false),
            watchHr = 71,
            nextUp =
                NextUp(
                    label = "GET READY",
                    title = "COSC 464",
                    whenText = "in 38 min",
                    meta = "SRP B01A · 16:00–18:00",
                    consequence = "Leave by 15:40 — 17 min to SRP B01A. You usually set off at 15:43.",
                    live = false,
                    kind = Commitment.Kind.CLASS,
                    actions = listOf(InterventionAction.GOING, InterventionAction.SKIP),
                ),
            ring = Ring(0.8f, "18", "MIN TO LEAVE"),
            alerts =
                listOf(
                    Alert("n1", "CHARGE_BEFORE_LEAVING", "Charge before you go — 60% won't last to 20:00", "60% now — at your usual 8%/hr about 5% by 20:00, when your last class ends", warn = false),
                    Alert("change:7", "CHANGE", "COSC 472 moves to Thu 10:00", "read in \"CS 4th Years\" at 13:05", warn = true, actions = listOf(InterventionAction.ACCEPT, InterventionAction.IGNORE), intervention = true),
                ),
            today =
                listOf(
                    Row("c1", "16:00", "COSC 464", "SRP B01A · until 18:00", "leave by 15:40", fixed = true, at = null),
                    Row("g1", "18:30", "Gym — Push", "until 19:30 · gym", "", fixed = true, at = null, routine = true),
                    Row("r1", "20:00", "Revision — COSC 472 CAT Thu", "until 21:30 · when you usually revise", "", fixed = true, at = null, routine = true),
                    Row("w1", "21:30", "Wind down", "tomorrow ready", "", fixed = true, at = null, routine = true),
                    Row("t1", "", "Print the lab report", "", "", fixed = false, at = null, taskId = "t1"),
                ),
            tomorrow = listOf(Row("c2", "08:00", "COSC 461", "SRP R403", "", fixed = true, at = null)),
            heard =
                listOf(
                    Heard("h1", "CHANGE", "COSC 472 moves to Thursday 10:00", "CS 4th Years", "13:05", "", "rule"),
                    Heard("h2", "CONFIRM", "COSC 464 is on today", "CS 4th Years", "11:40", "", "rule"),
                ),
            status = ConnectionStatus(Reachability.ONLINE, staleForMillis = 0L, pendingWrites = 0),
            watch = WatchTile(chosen = true, linked = true, battery = 62, hr = 71),
            placeTile = PlaceTile("HOSTEL", 12, "wifi"),
        )

    private val calendarAsk = listOf(SystemItem("calendar", "Your calendars", "So your Google Calendar events count as commitments."))

    @Test
    fun `home, a class soon`() = render("home-class-soon", classSoon, calendarAsk)

    /** The same state on a tall screen: everything under the core at once, for the design review. */
    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `home, a class soon, the whole scroll`() = render("home-class-soon-full", classSoon, calendarAsk)

    @Test
    fun `home, needs you opened`() =
        render("home-needs-you", classSoon, calendarAsk) {
            compose.onNodeWithText("NEEDS YOU · 2").performClick()
        }

    @Test
    fun `home, a quiet evening with the phone alone`() =
        render(
            "home-quiet-evening",
            HomeUiState(
                clock = "20:12",
                kicker = "TUE 06 OCT · HOSTEL · STUDYING",
                battery = com.jarvis.app.sensors.BatteryReading(0, 41, true),
                watchHr = 64,
                nextUp = NextUp("NOW", "Revision", "until 21:30", "COSC 472 · CAT Thu", "Seen in study apps since 20:02 — it counts. Then wind down at 21:30.", live = true, kind = Commitment.Kind.ROUTINE),
                ring = Ring(0.13f, "78", "MIN LEFT"),
                today =
                    listOf(
                        Row("r1", "20:00", "Revision — COSC 472 CAT Thu", "until 21:30 · when you usually revise", "", fixed = true, at = null, routine = true, live = true),
                        Row("w1", "21:30", "Wind down", "tomorrow ready", "", fixed = true, at = null, routine = true),
                        Row("b1", "22:30", "Bed", "8 h before 06:30", "", fixed = true, at = null, routine = true),
                    ),
                status = ConnectionStatus(Reachability.OFFLINE, staleForMillis = null, pendingWrites = 3),
                watch = WatchTile(chosen = true, linked = true, battery = 58, hr = 64),
                placeTile = PlaceTile("HOSTEL", 12, "wifi"),
            ),
        )

    /** Sunday evening: the week just gone, opened — the review is a sample in his shapes, not his week. */
    @Test
    fun `home, sunday evening with the week open`() {
        val review =
            WeekReview(
                from = java.time.LocalDate.of(2026, 10, 4),
                to = java.time.LocalDate.of(2026, 10, 10),
                classes = ClassWeek(attended = 8, missed = 1, skipped = 0, late = 2, unseen = 1, missedCodes = listOf("COSC 461")),
                gym = BlockWeek(2, 3),
                revision = BlockWeek(4, 6),
                money = MoneyWeek(1120.0, 1000.0, "shops" to 640.0, listOf("KPLC" to 2000.0)),
                sleep = SleepWeek(412, 5, 480),
                moved = "revision seen on 4 of 6 days, up from 2 of 6 the week before",
                ahead = listOf("COSC 472 CAT — Thursday 10:00", "Thursday is the fullest: 3 classes and a deadline", "Dev Club briefing — Wednesday 17:00"),
            )
        render(
            "home-sunday-week",
            HomeUiState(
                clock = "18:40",
                kicker = "SUN 11 OCT · HOSTEL · FREE",
                battery = com.jarvis.app.sensors.BatteryReading(0, 74, false),
                watchHr = 66,
                nextUp = NextUp("TOMORROW", "COSC 461", "08:00", "SRP R403 · 08:00–10:00", "Up at 06:30 — leave by 07:40.", live = false, kind = Commitment.Kind.CLASS),
                week = WeekCard(WeeklyReview.headline(review), WeeklyReview.lines(review), review.ahead),
                today =
                    listOf(
                        Row("r1", "20:00", "Revision — COSC 472 CAT Thu", "until 21:30 · when you usually revise", "", fixed = true, at = null, routine = true),
                        Row("w1", "21:30", "Wind down", "tomorrow ready", "", fixed = true, at = null, routine = true),
                    ),
                status = ConnectionStatus(Reachability.ONLINE, staleForMillis = 0L, pendingWrites = 0),
                watch = WatchTile(chosen = true, linked = true, battery = 71, hr = 66),
                placeTile = PlaceTile("HOSTEL", 12, "wifi"),
            ),
        ) { compose.onNodeWithText("REVIEW").performClick() }
    }

    /**
     * The watch face (v2): the week, drawn around the corner where oraimo puts its
     * clock. A sample week in his shapes; on the wrist the watch draws the time in
     * that corner, and a stand-in shows the whole.
     */
    @Test
    fun `the watch face`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val words = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_bold) ?: android.graphics.Typeface.SANS_SERIF
        val data = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) ?: android.graphics.Typeface.MONOSPACE
        fun slot(code: String, weekday: Int, start: String, venue: String) = com.jarvis.app.data.local.CachedSlot("$code-$weekday-$start", "c", code, code, weekday, start, start, venue, "Africa/Nairobi")
        val week =
            listOf(
                slot("COSC 461", 0, "08:00", "SRP R403"),
                slot("COSC 434", 0, "14:00", "SRP B01A"),
                slot("COSC 464", 1, "16:00", "SRP B01A"),
                slot("COSC 451", 2, "09:00", "LT 2"),
                slot("COSC 472", 3, "10:00", "SGT1"),
                slot("COSC 428", 3, "14:00", "LAB 4"),
                slot("COSC 461", 4, "08:00", "SRP R403"),
                slot("COSC 451", 4, "11:00", "LT 2"),
            )
        val cat = listOf(com.jarvis.app.data.local.CachedAssessment("a1", "COSC 472", "CAT", null, "2026-10-08", "10:00", null))
        for (corner in com.jarvis.app.brain.ClockCorner.values()) {
            val face = com.jarvis.app.brain.WatchFace.model(week, emptyList(), cat, java.time.LocalDate.of(2026, 10, 6), corner)
            val image = WatchFaceRenderer.render(face, words, data)
            val suffix = if (corner == com.jarvis.app.brain.ClockCorner.TOP_RIGHT) "" else "-bottom"
            save("watch-face$suffix", image)
            // On the wrist oraimo draws its clock in the corner left clear; a stand-in shows the whole.
            val onWrist = image.copy(Bitmap.Config.ARGB_8888, true)
            val clock =
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFF5EEE7.toInt()
                    textSize = 46f
                    typeface = words
                    textAlign = android.graphics.Paint.Align.RIGHT
                }
            val y = if (corner == com.jarvis.app.brain.ClockCorner.TOP_RIGHT) 70f else 272f
            Canvas(onWrist).drawText("15:22", onWrist.width - 20f, y, clock)
            save("watch-face$suffix-on-wrist", onWrist)
        }
    }

    /** The lock screen's picture (2026-09-25): a Thursday with a CAT, at the phone's size; the phone draws its clock at the top. */
    @Test
    fun `the lock screen`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val words = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_semibold) ?: android.graphics.Typeface.SANS_SERIF
        val data = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) ?: android.graphics.Typeface.MONOSPACE
        fun slot(code: String, weekday: Int, start: String, venue: String) = com.jarvis.app.data.local.CachedSlot("$code-$weekday-$start", "c", code, code, weekday, start, start, venue, "Africa/Nairobi")
        val week =
            listOf(
                slot("COSC 472", 3, "10:00", "SGT1"),
                slot("COSC 428", 3, "14:00", "LAB 4"),
                slot("COSC 461", 4, "08:00", "SRP R403"),
            )
        val cat = listOf(com.jarvis.app.data.local.CachedAssessment("a1", "COSC 472", "CAT", null, "2026-10-08", "10:00", null))
        val face = com.jarvis.app.brain.LockFaces.model(week, emptyList(), cat, java.time.LocalDate.of(2026, 10, 8))
        val picture = com.jarvis.app.surfaces.LockScreen.render(face, 1080, 2400, words, data)
        // The phone's own clock, as a stand-in, where the lock screen draws it.
        val clock =
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF5EEE7.toInt()
                textSize = 230f
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.NORMAL)
                textAlign = android.graphics.Paint.Align.CENTER
            }
        Canvas(picture).drawText("07:12", 540f, 560f, clock)
        save("lock-screen", picture)
    }
}
