package com.jarvis.app.screens

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.jarvis.app.brain.FaceModel
import com.jarvis.app.brain.InterventionAction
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
    @get:Rule val compose = createComposeRule()

    private val out = File(System.getProperty("jarvis.screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun save(name: String, bitmap: Bitmap) {
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun render(name: String, state: HomeUiState, systems: List<SystemItem> = emptyList(), before: () -> Unit = {}) {
        // The ring breathes; a still clock gives a still picture.
        compose.mainClock.autoAdvance = false
        compose.setContent { JarvisTheme { HomeContent(state, systems, HomeActions()) } }
        compose.mainClock.advanceTimeBy(600)
        before()
        compose.mainClock.advanceTimeBy(600)
        save(name, compose.onRoot().captureToImage().asAndroidBitmap())
    }

    private val classSoon =
        HomeUiState(
            kicker = "Tue 06 Oct · 15:22 · Hostel · Getting ready",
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
            ring = Ring(0.8f, "18", "TO LEAVE"),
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

    @Test
    fun `home, a class soon`() = render("home-class-soon", classSoon, listOf(SystemItem("calendar", "Your calendars", "So your Google Calendar events count as commitments.")))

    @Test
    fun `home, needs you opened`() =
        render("home-needs-you", classSoon, listOf(SystemItem("calendar", "Your calendars", "So your Google Calendar events count as commitments."))) {
            compose.onNodeWithText("NEEDS YOU · 2").performClick()
        }

    @Test
    fun `home, a quiet evening with the phone alone`() =
        render(
            "home-quiet-evening",
            HomeUiState(
                kicker = "Tue 06 Oct · 20:12 · Hostel · Studying",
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

    @Test
    fun `the watch face`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val words = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.chakra_petch_bold) ?: android.graphics.Typeface.SANS_SERIF
        val data = androidx.core.content.res.ResourcesCompat.getFont(context, com.jarvis.app.R.font.share_tech_mono_regular) ?: android.graphics.Typeface.MONOSPACE
        val face = FaceModel("JARVIS · TUE 06", "PHONE 60%", false, "COSC 464", "16:00 · SRP B01A", "LEAVE 15:40", 0.56, "TODAY KSH 180 / 300")
        save("watch-face", WatchFaceRenderer.render(face, words, data))
    }
}
