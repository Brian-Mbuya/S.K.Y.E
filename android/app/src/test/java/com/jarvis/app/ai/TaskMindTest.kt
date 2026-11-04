package com.jarvis.app.ai

import com.jarvis.app.data.remote.TaskReadOut
import org.junit.Assert.assertEquals
import org.junit.Test

/** A message is a task on the P4's word, in its words (2026-11-04); a Dell that never answers loses no job. */
class TaskMindTest {
    private val held =
        TaskMind.Held(
            messageId = "m1",
            convo = "eric",
            text = "Ebu check n send",
            chat = "Eric",
            group = false,
            sender = "Eric",
            at = 1_000L,
            fallback = "Check and send it",
            detail = "Asked in Eric",
            what = "asked_of_him",
            heldAt = 1_000L,
        )

    @Test
    fun `the P4's name is the task's name`() {
        val out = TaskMind.outcome(held, TaskReadOut(task = true, title = "Send Eric the file"), 2_000L)
        assertEquals(TaskMind.Outcome.Make("Send Eric the file"), out)
    }

    @Test
    fun `the P4 turning it down makes no task`() {
        assertEquals(TaskMind.Outcome.Decline, TaskMind.outcome(held, TaskReadOut(task = false), 2_000L))
    }

    @Test
    fun `no answer waits, and after a day the old way stands`() {
        assertEquals(TaskMind.Outcome.Wait, TaskMind.outcome(held, null, 2_000L))
        assertEquals(TaskMind.Outcome.Wait, TaskMind.outcome(held, TaskReadOut(task = null, why = "model error"), 2_000L))
        val late = held.heldAt + TaskMind.WAIT_MS
        assertEquals(TaskMind.Outcome.Make("Check and send it"), TaskMind.outcome(held, null, late))
    }

    @Test
    fun `a yes with no name is not a task yet`() {
        assertEquals(TaskMind.Outcome.Wait, TaskMind.outcome(held, TaskReadOut(task = true, title = " "), 2_000L))
    }
}
