package com.jarvis.app.brain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-14: JTL's bundle texts were chats to the P4 and plans "With JTL · 19:01" on the phone. */
class MessageTextServiceTest {
    @Test
    fun `companies are told from people`() {
        for (t in listOf("JTL", "Safaricom", "M-PESA", "MPESA", "KPLC", "NCBA", "22141", "Faiba 4G", "Equity Bank")) assertTrue(t, MessageText.service(t))
        for (t in listOf("Mum", "Davis", "lewis.dev", "@michelle.kobe", "GDG Chuka Main", "EB1/CS/23", "+254 758 799823", "Isaac Kahura(its_captain)", "")) assertFalse(t, MessageText.service(t))
    }

    @Test
    fun `a company's text is never a plan with it`() {
        val now = java.time.ZonedDateTime.of(2026, 10, 13, 9, 0, 0, 0, java.time.ZoneId.of("Africa/Nairobi"))
        val sms = MessageReader.line("JTL", "Dear BRIAN OTIENO, Your subscription for Daily 500MB valid until 19:01 today", now.toInstant().toEpochMilli(), conversationTitle = "JTL", isGroup = false, sender = "JTL")
        assertTrue(ChatRead.plan(sms, emptySet(), now) == null)
    }
}
