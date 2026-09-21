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
                    "tick" -> {
                        SensorWorker.enqueue(app)
                        Log.i(TAG, "worker enqueued")
                    }
                    "message" -> {
                        val title = intent.getStringExtra("title") ?: "Group"
                        val text = intent.getStringExtra("text") ?: return@launch
                        val change = com.jarvis.app.brain.ClassChangeIntake.handle(app, title, text)
                        Log.i(TAG, "message: " + (change?.headline ?: "no change detected"))
                    }
                    "routine" -> {
                        intent.getStringExtra("json")?.let { app.container.sensors.setRoutineJson(it) }
                        Log.i(TAG, "routine set")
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
