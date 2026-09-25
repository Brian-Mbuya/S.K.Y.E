package com.jarvis.app.launcher

import com.jarvis.app.launcher.DrawerPages.Order
import org.junit.Assert.assertEquals
import org.junit.Test

/** The drawer, v8 (2026-09-25): One UI's pages side to side, ordered and searched the same way every time. */
class DrawerPagesTest {
    private data class App(val label: String, val pkg: String, val minutes: Long = 0)

    private val apps =
        listOf(
            App("WhatsApp", "com.whatsapp", 900),
            App("calculator", "com.transsion.calculator"),
            App("Camera", "com.transsion.camera", 40),
            App("Calendar", "com.google.android.calendar", 5),
            App("M-PESA", "com.safaricom.mpesa.lifestyle", 40),
            App("Play Store", "com.android.vending"),
            App("Chrome", "com.android.chrome", 120),
        )

    private fun labels(list: List<App>) = list.map { it.label }

    @Test
    fun `by use puts what he lives in first and the never-opened last, ties by name`() {
        assertEquals(
            listOf("WhatsApp", "Chrome", "Camera", "M-PESA", "Calendar", "calculator", "Play Store"),
            labels(DrawerPages.order(apps, Order.BY_USE, { it.label }, { it.minutes })),
        )
        assertEquals(
            listOf("calculator", "Calendar", "Camera", "Chrome", "M-PESA", "Play Store", "WhatsApp"),
            labels(DrawerPages.order(apps, Order.A_TO_Z, { it.label }, { it.minutes })),
        )
    }

    @Test
    fun `pages are full but the last, and there is always one`() {
        val pages = DrawerPages.pages((1..23).toList(), 10)
        assertEquals(listOf(10, 10, 3), pages.map { it.size })
        assertEquals(listOf(emptyList<Int>()), DrawerPages.pages(emptyList<Int>(), 10))
        assertEquals(2, DrawerPages.pageOf((1..23).toList(), 10, 21))
        assertEquals(-1, DrawerPages.pageOf((1..23).toList(), 10, 99))
    }

    @Test
    fun `five across on a phone, four on a narrow one, rows to fit`() {
        assertEquals(5 to 6, DrawerPages.grid(390f, 600f))
        assertEquals(4 to 6, DrawerPages.grid(340f, 600f))
        assertEquals(5 to 3, DrawerPages.grid(390f, 150f))
        assertEquals(5 to 7, DrawerPages.grid(390f, 2000f))
    }

    @Test
    fun `a search finds the name first, then a word, then anywhere, then the package — the used one first`() {
        fun find(q: String) = labels(DrawerPages.search(apps, q, { it.label }, { it.pkg }, { it.minutes }))
        assertEquals(listOf("Camera", "Calendar", "calculator"), find("ca"))
        assertEquals(listOf("Play Store"), find("store"))
        assertEquals(listOf("M-PESA"), find("mpesa")) // only the package says it
        assertEquals(listOf("Chrome"), find("  CHR "))
        assertEquals(emptyList<String>(), find(""))
        assertEquals(emptyList<String>(), find("remind me at 5"))
    }
}
