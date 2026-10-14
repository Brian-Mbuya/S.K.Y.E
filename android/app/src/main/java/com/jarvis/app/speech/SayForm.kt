package com.jarvis.app.speech

import com.jarvis.app.brain.Briefing

/**
 * A line written for the screen, as it should be said (Brief v2, voice polish, 2026-10-14): "COSC 428 · 08:00–10:00 ·
 * SRP 101" read aloud was dots, dashes and "zero eight hundred". Times, unit codes and shillings as
 * [Briefing.speakable] has them, then no symbol left to be read out: a range is "to", a dot or bar a pause, a degree a
 * degree, an emoji nothing. Deterministic and instant; the phone's model takes about 8 s.
 */
object SayForm {
    private val RANGE = Regex("""(\d|am|pm|midday)\s*[–—-]\s*(?=\d|midday)""")
    private val PAUSE = Regex("""\s*[·•|—–]\s*|\s+-\s+""")
    private val LEFTOVER = Regex("""[^\p{L}\p{N}\s.,:;!?'’-]""")

    fun of(text: String): String =
        Briefing.speakable(text)
            .replace(RANGE, "$1 to ")
            .replace("%", " percent")
            .replace("°C", " degrees")
            .replace("°", " degrees")
            .replace("&", " and ")
            .replace(Regex("""\s*[→⇒]\s*"""), ", then ")
            .replace(Regex("""(\p{L})\s*\+\s*(\p{L})"""), "$1 and $2")
            .replace("…", ".")
            .replace(PAUSE, ", ")
            .replace(Regex("""\s*[()\[\]{}]\s*"""), ", ")
            .replace("/", " ")
            .replace(LEFTOVER, " ")
            .replace(Regex("""\s+([,.!?;:])"""), "$1")
            .replace(Regex("""([,;:])(?:\s*[,;:])+"""), "$1")
            .replace(Regex("""[,;:]\s*([.!?])"""), "$1")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trim(',', ' ')

    /**
     * Whether a line sent to the ears stays private: earphones on, and nothing that plays out loud in the room taking the
     * sound (Brief v2: "a Bluetooth speaker or car would play a private alert out loud"). [outputs] are the phone's audio
     * outputs as (AudioDeviceInfo type, the Bluetooth device class, or null when it is not Bluetooth or not known).
     */
    fun private(outputs: List<Pair<Int, Int?>>): Boolean {
        val ears = outputs.filter { (type, cls) -> type in WIRED || (type in BLUETOOTH && cls in HEADPHONES) || type == BLE_HEADSET }
        val loud = outputs.filter { (type, cls) -> (type in BLUETOOTH && cls !in HEADPHONES) || type in ROOM }
        return ears.isNotEmpty() && loud.isEmpty()
    }

    // AudioDeviceInfo types, spelled out so the decision is testable off a phone.
    private const val TYPE_WIRED_HEADSET = 3
    private const val TYPE_WIRED_HEADPHONES = 4
    private const val TYPE_BLUETOOTH_SCO = 7
    private const val TYPE_BLUETOOTH_A2DP = 8
    private const val TYPE_HDMI = 9
    private const val TYPE_USB_HEADSET = 22
    private const val TYPE_BLE_HEADSET = 26
    private const val TYPE_BLE_SPEAKER = 27
    private const val TYPE_BLE_BROADCAST = 30
    const val BLE_HEADSET = TYPE_BLE_HEADSET
    val WIRED = setOf(TYPE_WIRED_HEADSET, TYPE_WIRED_HEADPHONES, TYPE_USB_HEADSET)
    val BLUETOOTH = setOf(TYPE_BLUETOOTH_A2DP, TYPE_BLUETOOTH_SCO)
    private val ROOM = setOf(TYPE_HDMI, TYPE_BLE_SPEAKER, TYPE_BLE_BROADCAST)

    // BluetoothClass.Device: what counts as on his head.
    const val HEADPHONES_CLASS = 0x0418
    const val WEARABLE_HEADSET_CLASS = 0x0404
    const val HANDSFREE_CLASS = 0x0408
    // Not hands-free (0x0408): car kits say that too.
    private val HEADPHONES = setOf(HEADPHONES_CLASS, WEARABLE_HEADSET_CLASS)
}
