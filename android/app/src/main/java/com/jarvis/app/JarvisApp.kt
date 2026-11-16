package com.jarvis.app

import android.app.Application
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.NotificationChannels
import com.jarvis.app.notifications.ReminderSyncWorker
import com.jarvis.app.sensors.MotionSensor
import kotlinx.coroutines.launch

/** Application entry point. Holds the manual DI container. */
class JarvisApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // The morning voice, back on once at his word (2026-10-19); the switch stays his.
        com.jarvis.app.speech.Voice.turnOnOnce(this)
        // Channels must exist before the first alarm fires, and the window
        // must be kept fresh even if the user never opens the app.
        NotificationChannels.ensure(this)
        ReminderSyncWorker.schedulePeriodic(this)
        ReminderSyncWorker.enqueue(this)
        // Observed motion (§25): a no-op without the ACTIVITY_RECOGNITION grant or Play Services.
        MotionSensor.register(this)
        // Every fix another app pays for is kept (2026-11-15): free accuracy between ticks.
        com.jarvis.app.sensors.Flp.registerPassive(this)
        // The phone's pedometer, listened to while the process lives (2026-10-09): it only speaks on a step.
        com.jarvis.app.sensors.PhoneSteps.start(this)
        // The watch's buttons become Jarvis's the moment the process is up.
        container.wrist.start(container.scope)
        // The watch he wears is linked without a tap once Bluetooth is granted (2026-09-23).
        container.scope.launch { runCatching { container.watch.autoLink() } }
        // A fresh install runs by itself (2026-10-27): every signal on unless he turned it off, and what the old Skye
        // learned taken back from the Dell once.
        // His saved choices come back first; the defaults fill only what he never chose (an "off" he set survives).
        container.scope.launch {
            runCatching { com.jarvis.app.data.sync.PhoneMemory.restoreIfFresh(container, this@JarvisApp) }
            if (com.jarvis.app.data.sync.PhoneMemory.settled(this@JarvisApp)) runCatching { container.sensors.signalsOnByDefault() }
        }
    }
}
