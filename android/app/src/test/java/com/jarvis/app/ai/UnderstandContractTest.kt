package com.jarvis.app.ai

import com.jarvis.app.brain.MessageIntake
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dual brain M1 (2026-10-09): the phone keeps shared/contracts/understand.v1.json, as the Dell does. */
class UnderstandContractTest {
    private val contract = Json.parseToJsonElement(File("../../shared/contracts/understand.v1.json").readText()).jsonObject

    @Test
    fun `applyModel handles every kind, and the phone's labels are the documented subset`() {
        val kinds = contract.getValue("kinds").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals("understand/1", contract.getValue("contract").jsonPrimitive.content)
        assertTrue("applyModel misses ${kinds - MessageIntake.MODEL_KINDS}", MessageIntake.MODEL_KINDS.containsAll(kinds))
        val phone = contract.getValue("phone_labels").jsonObject.getValue("kinds").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(phone, MessageMind.LABELS)
        assertTrue(kinds.containsAll(MessageMind.LABELS))
        assertEquals(0.4, contract.getValue("acts_at").jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(GoldenSet.ACTS_AT, contract.getValue("acts_at").jsonPrimitive.content.toDouble(), 0.0)
    }
}
