package com.jarvis.app.brain

import com.jarvis.app.brain.TaskWhere.Where
import com.jarvis.app.control.OpenChat
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2026-10-14, Brian: "not every task happens at campus, some are online, some are in town … context matters". */
class TaskWhereTest {
    @Test
    fun `a task's own words say where it happens`() {
        assertEquals(Where.ONLINE, TaskWhere.infer("Answer the setup-file question"))
        assertEquals(Where.ONLINE, TaskWhere.infer("Join the GDG meet", "link in the group"))
        assertEquals(Where.TOWN, TaskWhere.infer("Buy bread"))
        assertEquals(Where.TOWN, TaskWhere.infer("Withdraw cash at the agent"))
        assertEquals(Where.CAMPUS, TaskWhere.infer("See the lecturer about the CAT"))
        assertEquals(Where.STUDY, TaskWhere.infer("Revise COSC 428 at Hillside"))
        assertEquals(Where.HOME, TaskWhere.infer("Do laundry"))
        assertEquals(Where.ANYWHERE, TaskWhere.infer("Prep for the GDG sessions"))
        // Online is never a trip: "call the bank" is a call.
        assertEquals(Where.ONLINE, TaskWhere.infer("Call the bank"))
    }

    @Test
    fun `a chat opens the first way that works`() {
        val wa = OpenChat.ways("com.whatsapp", "+254 758 799823", hasNotification = false)
        assertEquals(listOf(OpenChat.Way.Link("https://wa.me/254758799823", "com.whatsapp"), OpenChat.Way.App("com.whatsapp")), wa)
        assertEquals(OpenChat.Way.Notification, OpenChat.ways("com.whatsapp", "Davis", hasNotification = true).first())
        assertEquals(listOf(OpenChat.Way.App("com.whatsapp")), OpenChat.ways("com.whatsapp", "Davis", hasNotification = false))
        assertEquals(OpenChat.Way.Link("https://ig.me/m/lewis.dev", "com.instagram.android"), OpenChat.ways("com.instagram.android", "@lewis.dev", false).first())
        assertEquals(emptyList<OpenChat.Way>(), OpenChat.ways(null, "Davis", false))
    }
}
