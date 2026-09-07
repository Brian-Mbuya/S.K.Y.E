package com.jarvis.app

import android.app.Application
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.NotificationChannels
import com.jarvis.app.notifications.ReminderSyncWorker

/** Application entry point. Holds the manual DI container. */
class JarvisApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Channels must exist before the first alarm fires, and the window
        // must be kept fresh even if the user never opens the app.
        NotificationChannels.ensure(this)
        ReminderSyncWorker.schedulePeriodic(this)
        ReminderSyncWorker.enqueue(this)
    }
}
