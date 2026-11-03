package com.jarvis.app.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The crashes of 2026-11-01 22:57 and 11-02 23:32: `Mutex.tryLock` on null in `HomeViewModel.readAndRender`, from the
 * constructor. viewModelScope is Main.immediate, so the `init` that collects the worker's ticks runs its first render
 * inside the constructor when a tick is already there; every field that render touches must be declared above it.
 */
class InitOrderTest {
    @Test
    fun `the render lock is declared before the init that can render`() {
        val src = File("src/main/java/com/jarvis/app/ui/HomeViewModel.kt").readText()
        val lock = src.indexOf("private val rendering = ")
        val again = src.indexOf("private var renderAgain")
        val init = src.indexOf("container.ticks.collect")
        assertTrue("fields found", lock > 0 && again > 0 && init > 0)
        assertTrue("rendering and renderAgain must come before the init that collects ticks", lock < init && again < init)
    }
}
