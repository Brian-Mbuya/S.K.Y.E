package com.jarvis.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The simulator's back door — **debug builds only** (this file lives in
 * `src/debug`, and the receiver is declared in the debug manifest). It lets
 * `scripts/sim.sh` drive a scenario on the emulator from adb without
 * tapping through the settings sheet:
 *
 *     adb shell am broadcast -a com.jarvis.app.debug.SIM --es op connect --es url https://… --es token …
 *     adb shell am broadcast -a com.jarvis.app.debug.SIM --es op sensors --ez on true
 *     adb shell am broadcast -a com.jarvis.app.debug.SIM --es op place --es ssid AndroidWifi --es place HOME
 *     adb shell am broadcast -a com.jarvis.app.debug.SIM --es op tick
 *     adb shell am broadcast -a com.jarvis.app.debug.SIM --es op read     # the phone's model reads the newest line now
 *
 * The release build has no such receiver; nothing here ships to the phone.
 */
class SimReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val app = context.applicationContext as JarvisApp
        val op = intent.getStringExtra("op") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (op) {
                    "connect" -> {
                        intent.getStringExtra("url")?.let { app.container.settings.setBaseUrl(it) }
                        intent.getStringExtra("token")?.let { app.container.settings.setToken(it) }
                        Log.i(TAG, "connection set")
                    }
                    "sensors" -> {
                        val on = intent.getBooleanExtra("on", true)
                        Sensor.entries.forEach { app.container.sensors.setEnabled(it, on) }
                        Log.i(TAG, "sensors ${if (on) "on" else "off"}")
                    }
                    "place" -> {
                        val ssid = intent.getStringExtra("ssid") ?: return@launch
                        val place = intent.getStringExtra("place") ?: return@launch
                        app.container.sensors.setPlace(ssid, place)
                        Log.i(TAG, "$ssid is $place")
                    }
                    "spot" -> {
                        // A named spot on the map, as Settings → Places names one.
                        val place = intent.getStringExtra("place") ?: return@launch
                        val lat = intent.getStringExtra("lat")?.toDoubleOrNull() ?: return@launch
                        val lon = intent.getStringExtra("lon")?.toDoubleOrNull() ?: return@launch
                        app.container.sensors.addSpot(com.jarvis.app.sensors.NamedSpot("sim · $place", lat, lon, 150, place))
                        Log.i(TAG, "spot $place at $lat, $lon")
                    }
                    "tick" -> {
                        SensorWorker.enqueue(app)
                        Log.i(TAG, "worker enqueued")
                    }
                    "ask" -> {
                        // The on-phone brain, timed: --es text "what's next?"
                        // Off the broadcast's 60-second clock: a cold model can take longer than that.
                        val text = intent.getStringExtra("text") ?: return@launch
                        app.container.scope.launch {
                            val t0 = System.currentTimeMillis()
                            val turn = runCatching { app.container.mind.turn(text) }
                            Log.i(TAG, "ask in ${System.currentTimeMillis() - t0} ms on ${app.container.brainModel.backend}: ${turn.getOrNull()?.decision ?: turn.exceptionOrNull()} → ${turn.getOrNull()?.result?.message}")
                        }
                    }
                    "message" -> {
                        val title = intent.getStringExtra("title") ?: "Group"
                        val text = intent.getStringExtra("text") ?: return@launch
                        // --es convo / --es sender / --ez group: the MessagingStyle a real WhatsApp post carries.
                        val convo = intent.getStringExtra("convo")
                        val sender = intent.getStringExtra("sender")
                        val group = if (intent.hasExtra("group")) intent.getBooleanExtra("group", true) else null
                        val captured = com.jarvis.app.brain.MessageIntake.handle(app, title, text, conversationTitle = convo, isGroup = group, sender = sender)
                        Log.i(TAG, "message → " + (if (captured.isEmpty) "nothing" else (captured.captured + captured.notes.map { "note: $it" }).joinToString(" · ")))
                    }
                    "read" -> {
                        // The phone's model reads the newest line it may read now, without waiting for the worker's gates
                        // (roadmap M1's robot: plant a line, read it, answer the reading on the screen).
                        app.container.scope.launch {
                            val now = System.currentTimeMillis()
                            val line = com.jarvis.app.ai.MessageMind.waiting(app.container.messages.since(now - 60 * 60_000L), now).firstOrNull()
                            val read = line?.let { runCatching { com.jarvis.app.ai.MessageMind.readLine(app, it.id, now) }.getOrNull() }
                            Log.i(TAG, "read → ${line?.id ?: "no line waiting"}: $read · ${line?.let { app.container.messages.byId(it.id)?.kind }}")
                        }
                    }
                    "slot" -> {
                        // A class in the timetable, kept on this copy only (roadmap M2's robot: a day to cancel and undo).
                        //   --es code "COSC 428" --ei weekday 3 --es start 10:00 --es end 13:00 --es venue "SRP B01C"
                        val code = intent.getStringExtra("code") ?: return@launch
                        val weekday = intent.getIntExtra("weekday", -1).takeIf { it in 0..6 } ?: return@launch
                        val start = intent.getStringExtra("start") ?: return@launch
                        val end = intent.getStringExtra("end") ?: return@launch
                        val slot = com.jarvis.app.data.local.CachedSlot("sim:$code:$weekday", "sim:$code", code, code, weekday, start, end, intent.getStringExtra("venue"), java.time.ZoneId.systemDefault().id)
                        app.container.database.academicDao().putSlots(listOf(slot))
                        Log.i(TAG, "slot $code day $weekday $start–$end")
                    }
                    "day" -> {
                        // Today's classes as the plan, the alarms and the ring read them (ContextEngine → resolveDay).
                        val ctx = app.container.context.build()
                        val on = com.jarvis.app.brain.ScheduleEngine.today(com.jarvis.app.brain.ClassChanges.apply(ctx.slots, ctx.now.toLocalDate(), ctx.changes), ctx.now)
                        Log.i(TAG, "day → " + on.joinToString(" · ") { "${it.code} ${it.start.toLocalTime()}" }.ifBlank { "no classes" })
                    }
                    "brief" -> {
                        // The morning brief as the template has it and as the phone's model rewrites it (roadmap M6). Silent.
                        app.container.scope.launch {
                            val ctx = app.container.context.build()
                            val facts = com.jarvis.app.brain.Briefing.morningBody(ctx)
                            val t0 = System.currentTimeMillis()
                            val ok = runCatching { com.jarvis.app.ai.BriefWriter.write(app, ctx) }.getOrDefault(false)
                            Log.i(TAG, "brief facts: $facts")
                            Log.i(TAG, "brief model wrote: ${com.jarvis.app.ai.BriefWriter.lastText(app)}")
                            Log.i(TAG, "brief ${if (ok) "written" else "refused"} in ${System.currentTimeMillis() - t0} ms: ${com.jarvis.app.ai.BriefWriter.lastNote(app)}")
                            Log.i(TAG, "brief said: " + com.jarvis.app.brain.Briefing.assemble(ctx, com.jarvis.app.ai.BriefWriter.written(app, ctx.now.toLocalDate(), facts) ?: facts))
                        }
                    }
                    "brief_show" -> {
                        // The morning brief's sheet on HOME at any hour, fresh: not read, not popped (2026-10-22's robot).
                        app.getSharedPreferences("skye_brief_card", android.content.Context.MODE_PRIVATE).edit().clear().putBoolean("force", intent.getBooleanExtra("on", true)).commit()
                        Log.i(TAG, "brief_show → ${intent.getBooleanExtra("on", true)}")
                    }
                    "brief_p4" -> {
                        // The morning brief written by the P4, with the day's suggestions (needs a token for the Dell).
                        app.container.scope.launch {
                            val ctx = app.container.context.build()
                            val t0 = System.currentTimeMillis()
                            val ok = runCatching { com.jarvis.app.ai.BriefWriter.writeOnDell(app, ctx) }.getOrDefault(false)
                            Log.i(TAG, "brief_p4 advice: ${com.jarvis.app.ai.BriefWriter.advice(ctx)}")
                            Log.i(TAG, "brief_p4 ${if (ok) "written" else "not written"} in ${System.currentTimeMillis() - t0} ms: ${com.jarvis.app.ai.BriefWriter.lastNote(app)} · ${com.jarvis.app.ai.BriefWriter.lastText(app)}")
                        }
                    }
                    "ask_direct" -> {
                        // A line answered as the bar answers a question (Direct, with its manners), timed; works locked.
                        val text = intent.getStringExtra("text") ?: return@launch
                        app.container.scope.launch {
                            val t0 = System.currentTimeMillis()
                            val ctx = app.container.context.build()
                            val said = runCatching { com.jarvis.app.ai.Direct.answer(app, ctx, text) }.getOrElse { "error: ${it.javaClass.simpleName}" }
                            Log.i(TAG, "direct “$text” in ${System.currentTimeMillis() - t0} ms → ${said.replace('\n', ' ')}")
                        }
                    }
                    "voices" -> {
                        // Every voice the phone's speech engine has, for picking the least robotic one. Silent: lists only.
                        var t: android.speech.tts.TextToSpeech? = null
                        t = android.speech.tts.TextToSpeech(app) { status ->
                            val e = t ?: return@TextToSpeech
                            Log.i(TAG, "voices: engine ${e.defaultEngine} status $status default ${e.defaultVoice?.name}")
                            runCatching { e.voices }.getOrNull().orEmpty().filter { it.locale.language == "en" }.sortedBy { it.name }.forEach { v ->
                                Log.i(TAG, "voice ${v.name} ${v.locale} q=${v.quality} lat=${v.latency} net=${v.isNetworkConnectionRequired} feat=${v.features}")
                            }
                            e.shutdown()
                        }
                    }
                    "mpesa" -> {
                        // An M-Pesa message through the listener's own path: parse, merge by code.
                        val text = intent.getStringExtra("text") ?: return@launch
                        val at = intent.getLongExtra("at", System.currentTimeMillis())
                        val tx = com.jarvis.app.sensors.Mpesa.parse("sms", "MPESA", text)
                        val changed = tx?.let { app.container.database.ledgerDao().record(com.jarvis.app.sensors.Money.row(it, at)) } ?: false
                        Log.i(TAG, "mpesa → ${tx?.kind ?: "not a transaction"} ${tx?.amountKes ?: ""} ${if (changed) "recorded" else "unchanged"}")
                    }
                    "decision" -> {
                        // A spoken nudge from [minutes] ago, as the worker would have logged it.
                        val action = intent.getStringExtra("action") ?: return@launch
                        val minutes = intent.getIntExtra("minutes", 0)
                        val reasons = intent.getStringExtra("reasons") ?: action
                        app.container.database.decisionDao().put(
                            com.jarvis.app.data.local.DecisionRow(
                                id = java.util.UUID.randomUUID().toString(),
                                at = System.currentTimeMillis() - minutes * 60_000L,
                                action = action,
                                reasons = reasons,
                                spoke = true,
                                suppressedBy = null,
                                urgent = false,
                                response = null,
                                synced = true,
                            )
                        )
                        Log.i(TAG, "decision $action $minutes min ago")
                    }
                    "routine" -> {
                        intent.getStringExtra("json")?.let { app.container.sensors.setRoutineJson(it) }
                        Log.i(TAG, "routine set")
                    }
                    "plan" -> {
                        app.container.sensors.setRoutineJson(com.jarvis.app.sensors.Routine.jarvisPlan().toJson())
                        Log.i(TAG, "jarvis plan applied")
                    }
                    "health" -> {
                        // Stand in for the watch: write a Health Connect snapshot directly, so
                        // the rhythm override and the WATCH readout can be seen on the emulator,
                        // where Health Connect has no real data. wake/bed drive the sleep nights.
                        val wake = java.time.LocalTime.parse(intent.getStringExtra("wake") ?: "07:05")
                        val bed = java.time.LocalTime.parse(intent.getStringExtra("bed") ?: "23:40")
                        val steps = intent.getIntExtra("steps", 4200)
                        val hr = intent.getIntExtra("hr", 72)
                        val today = java.time.LocalDate.now()
                        // --ez today true: last night too (a night is dated by the morning it ended, 2026-11-03).
                        val from = if (intent.getBooleanExtra("today", false)) 0 else 1
                        val nights =
                            (from..7).map { i ->
                                com.jarvis.app.sensors.SleepNight(today.minusDays(i.toLong()), bed, wake, java.time.Duration.between(bed, wake).toMinutes().toInt().let { if (it <= 0) it + 24 * 60 else it })
                            }
                        val snapshot =
                            com.jarvis.app.sensors.HealthSnapshot(
                                at = System.currentTimeMillis(),
                                steps = steps,
                                heartRate = hr,
                                heartRateAt = System.currentTimeMillis(),
                                nights = nights,
                            )
                        app.container.sensors.setHealthSnapshot(snapshot)
                        Log.i(TAG, "seeded health: wake $wake bed $bed steps $steps hr $hr x7")
                    }
                    "task" -> {
                        // An open task first seen [days] ago (the coach's "carried over", 2026-11-03):
                        //   --es title "Edit video for publicity" --ei days 2
                        val title = intent.getStringExtra("title") ?: return@launch
                        val days = intent.getIntExtra("days", 1).toLong()
                        val id = "sim-task-" + title.hashCode().toUInt()
                        app.container.database.taskDao().put(listOf(com.jarvis.app.data.local.CachedTask(id, title, null, "pending", System.currentTimeMillis())))
                        app.getSharedPreferences("jarvis_task_ages", android.content.Context.MODE_PRIVATE).edit().putString(id, java.time.LocalDate.now().minusDays(days).toString()).commit()
                        Log.i(TAG, "task “$title”, open $days days")
                    }
                    "filmslot" -> {
                        // A watch slot now with a small made-up slate, to walk NEEDS YOU through it. No token: nothing reaches the Dell.
                        val now = java.time.ZonedDateTime.now()
                        fun t(id: String, name: String, traits: Map<String, Int>, tone: String) = com.jarvis.app.data.remote.FilmTitleOut(id, "movie", name, 2015, 1, rating = 8.0, traits = traits, tone = tone, pitch = "Test pitch for $name.")
                        val titles = listOf(t("tt1", "Warm One", mapOf("comfort" to 3, "funny" to 2), "light"), t("tt2", "Dark One", mapOf("devastating" to 3), "heavy"), t("tt3", "Sharp One", mapOf("mind_game" to 3), "medium"))
                        val list = listOf(com.jarvis.app.data.remote.FilmLine("Hannibal", status = "ask", choices = listOf(com.jarvis.app.data.remote.FilmChoice("tt9", "Hannibal (2013 series, 8.5)"))))
                        com.jarvis.app.ai.FilmBook.keep(app, com.jarvis.app.data.remote.FilmSlate(titles = titles, taste = mapOf("funny" to 0.7), list = list))
                        val start = intent.getStringExtra("at")?.let { java.time.LocalTime.parse(it) } ?: now.toLocalTime().withSecond(0).withNano(0)
                        com.jarvis.app.ai.FilmBook.keepPlan(app, listOf(com.jarvis.app.brain.FilmSlots.Slot(now.toLocalDate(), start, 240, true)))
                        Log.i(TAG, "film slot at $start")
                    }
                    "geo" -> {
                        // What the phone's geocoder and OpenStreetMap say at a point (--es lat --es lon), else at the last fix.
                        val fix = com.jarvis.app.sensors.Sensors.lastLocation(app)
                        val lat = intent.getStringExtra("lat")?.toDoubleOrNull() ?: fix?.lat ?: return@launch
                        val lon = intent.getStringExtra("lon")?.toDoubleOrNull() ?: fix?.lon ?: return@launch
                        val g = com.jarvis.app.places.PlaceNamer.lookUp(app, lat, lon)
                        Log.i(TAG, "geo %.5f,%.5f geocoder: feature=${g?.feature} premises=${g?.premises} street=${g?.thoroughfare} sub=${g?.subLocality} town=${g?.locality} lines=${g?.lines}".format(lat, lon))
                        val guess = g?.let { com.jarvis.app.brain.PlaceKinds.classify(it) }
                        val pois = com.jarvis.app.places.NearbyPlaces.around(app, lat, lon)
                        Log.i(TAG, "geo osm: " + pois.take(8).joinToString(" · ") { "${it.name} (${it.kind}, ${it.metres} m)" }.ifBlank { "nothing named within ${com.jarvis.app.places.NearbyPlaces.RADIUS_M} m" })
                        Log.i(TAG, "geo said before: ${guess?.label} (sure ${guess?.confident}) · now: ${guess?.let { com.jarvis.app.brain.PlaceKinds.withNearby(it, pois) }}")
                    }
                    "coach" -> {
                        // What the coach says now, and the Body page's sleep card.
                        val ctx = app.container.context.build()
                        val card = com.jarvis.app.brain.SleepCard.of(ctx.sleepNights, ctx.now, ctx.upNow)
                        Log.i(TAG, "sleep card: ${card.title} · ${card.verdict} · ${card.note}")
                        ctx.coach.forEach { Log.i(TAG, "coach: $it") }
                        ctx.routineToday.forEach { Log.i(TAG, "plan: ${it.key} ${it.start.toLocalTime()}–${it.end?.toLocalTime()} ${it.note.orEmpty()}") }
                    }
                    "seedrhythm" -> {
                        // Seven days of screen readings: up ~06:55, last lit ~22:45, so the
                        // rhythm engine has a real week to notice a drift from the plan.
                        val wake = intent.getStringExtra("wake") ?: "06:55"
                        val sleep = intent.getStringExtra("sleep") ?: "22:45"
                        val zone = java.time.ZoneId.systemDefault()
                        val today = java.time.LocalDate.now()
                        val rows = mutableListOf<com.jarvis.app.data.local.ReadingRow>()
                        for (i in 1..7) {
                            val date = today.minusDays(i.toLong())
                            val w = java.time.LocalTime.parse(wake)
                            val sl = java.time.LocalTime.parse(sleep)
                            rows += com.jarvis.app.data.local.ReadingRow(source = "screen", at = date.atTime(w).atZone(zone).toInstant().toEpochMilli(), json = "{\"screen_on\":\"true\"}")
                            val sd = if (sl < java.time.LocalTime.of(4, 0)) date.plusDays(1) else date
                            rows += com.jarvis.app.data.local.ReadingRow(source = "screen", at = sd.atTime(sl).atZone(zone).toInstant().toEpochMilli(), json = "{\"screen_on\":\"true\"}")
                        }
                        rows.forEach { app.container.database.readingDao().put(it) }
                        Log.i(TAG, "seeded rhythm: wake $wake sleep $sleep x7")
                    }
                    else -> Log.w(TAG, "unknown op $op")
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val TAG = "jarvis.sim"
        const val ACTION = "com.jarvis.app.debug.SIM"
    }
}
