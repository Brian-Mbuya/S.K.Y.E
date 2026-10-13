package com.jarvis.app.launcher

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.Row as DayRow
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType

/**
 * Everything the search line understands, one tap from the › (2026-10-09, Brian: "put something small,
 * like a reveal menu that shows all the commands that I will use"). A tap puts the line in the field to
 * finish; "move" on its own lists what can be moved instead.
 */
object CommandMenu {
    data class Item(val name: String, val line: String, val example: String)

    val ITEMS =
        listOf(
            Item("Remind me", "remind me to ", "remind me to call mum at 6pm · kesho saa nane"),
            Item("Repeat a reminder", "remind me to ", "remind me to take vitamins every day at 8am"),
            Item("Wake me", "wake me at ", "wake me at 6:30 · every weekday · move my alarm to 7 · no alarm tomorrow · my alarms"),
            Item("Deadline", "COSC ", "COSC 451 assignment due Friday 5pm · CAT 434 on 3 Nov 9am"),
            Item("Look it up", "look up ", "look up Chuka University · search for cheap flights"),
            Item("Stop something repeating", "stop ", "stop take vitamins · stop wake up"),
            Item("Move something", "move", "pick it, then set the time"),
            Item("Not today", "not today ", "not today gym"),
            Item("Task with a checklist", "pack for the trip: ", "pack for Nairobi: charger, ID, two shirts"),
            Item("Tick something off", "done with ", "done with the 451 assignment · laundry is done"),
            Item("Delete a task", "delete task ", "delete task buy rice"),
            Item("A habit", "read for 20 min every night at 21:00", "read for 20 min every night at 21:00"),
            Item("Stop a habit", "stop ", "stop reading every night"),
            Item("Timer", "timer ", "timer 25"),
            Item("What's next", "what's next", "the next thing, and when to leave"),
            Item("Status", "status", "where the day stands"),
            Item("Why …?", "why ", "why is revision at 15:00?"),
            Item("Will it rain?", "will it rain?", "the next three hours"),
            Item("Remember", "remember that ", "remember that the lab is S 207"),
            Item("Find my watch", "find my watch", "buzzes it"),
            Item("Gym", "start gym", "start gym · finish gym"),
            Item("Directions", "directions to ", "directions to the library"),
            Item("Open an app", "open ", "open whatsapp"),
            Item("Reply to a chat", "reply to ", "reply to Kevin: on my way · asked before sending"),
            Item("Control the phone", "read the screen", "go back · tap send · type … · scroll down · read the screen"),
        )

    /** "move" (or "edit") with nothing after it: show what can be moved. */
    private val MOVE_ONLY = Regex("""^(?:move|edit|change|reschedule)(?:\s+(?:a|my|the|something))?(?:\s+(?:task|reminder|thing|block))?$""")

    fun isMoveOnly(query: String): Boolean = MOVE_ONLY.matches(query.trim().lowercase())

    fun isMenu(query: String): Boolean = query.trim() in setOf("/", "?")
}

@Composable
internal fun CommandList(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text("TELL JARVIS", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent)
        Spacer(Modifier.height(8.dp))
        CommandMenu.ITEMS.forEach { item ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).clickable { onPick(item.line) }.padding(vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("›", fontSize = 15.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, fontSize = 15.sp, color = JarvisColors.Text)
                    Text(item.example, fontSize = 12.sp, color = JarvisColors.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** "move": what is coming up and can be moved — a tap opens it with its time to set. */
@Composable
internal fun UpcomingList(rows: List<DayRow>, onOpen: (DayRow) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text("MOVE WHICH?", fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent)
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) Text("Nothing ahead that moves — classes and sleep keep their times.", fontSize = 13.sp, color = JarvisColors.TextMuted)
        rows.forEach { row ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(4.dp)).clickable { onOpen(row) }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.time.ifBlank { "·" }, fontSize = 13.sp, fontFamily = JarvisType.Data, color = JarvisColors.Accent, modifier = Modifier.width(56.dp))
                Text(row.title, fontSize = 15.sp, color = JarvisColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("set time ›", fontSize = 11.sp, color = JarvisColors.TextFaint)
            }
        }
    }
}
