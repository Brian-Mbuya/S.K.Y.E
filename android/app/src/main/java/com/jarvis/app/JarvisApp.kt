package com.jarvis.app

import android.app.Application
import com.jarvis.app.di.AppContainer

/** Application entry point. Holds the manual DI container. */
class JarvisApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
