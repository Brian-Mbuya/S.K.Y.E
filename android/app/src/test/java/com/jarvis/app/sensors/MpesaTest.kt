package com.jarvis.app.sensors

import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MpesaTest {
    @Test
    fun `a sent confirmation yields amount, balance and direction`() {
        val text =
            "RJK4X1 Confirmed. Ksh2,340.00 sent to JANE DOE on 20/9/26 at 11:20 AM. " +
                "New M-PESA balance is Ksh8,105.50. Transaction cost, Ksh33.00."
        val f = Mpesa.parse("com.android.messaging", "MPESA", text)!!
        assertEquals(2340.0, f["amount_kes"]!!.jsonPrimitive.doubleOrNull!!, 0.001)
        assertEquals(8105.5, f["balance_kes"]!!.jsonPrimitive.doubleOrNull!!, 0.001)
        assertEquals("\"out\"", f["direction"].toString())
    }

    @Test
    fun `money received is in`() {
        val text = "You have received Ksh500.00 from JOHN on 20/9/26. New M-PESA balance is Ksh1,000.00"
        val f = Mpesa.parse("com.safaricom.mpesa", "M-PESA", text)!!
        assertEquals("\"in\"", f["direction"].toString())
    }

    @Test
    fun `other notifications are not money`() {
        assertNull(Mpesa.parse("com.whatsapp", "Jane", "see you at 2"))
        assertNull(Mpesa.parse("com.android.messaging", "MPESA", "Your M-PESA statement is ready"))
        assertEquals(false, Mpesa.looksLikeMpesa("com.bank", "Balance", "Ksh 20 airtime bought"))
    }
}
