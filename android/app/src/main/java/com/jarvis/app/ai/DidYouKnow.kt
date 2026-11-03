package com.jarvis.app.ai

import java.time.LocalDate
import org.json.JSONObject

/**
 * One interesting fact a day for the news (2026-11-03, Brian: "add some interesting facts and tips in the news"): an event
 * from Wikipedia's "on this day" for today's date, the one that touches his topics first (tech, his campus life, football
 * …), else the most recent. Free, no key; the date is all that is sent.
 */
object DidYouKnow {
    fun url(date: LocalDate): String = "https://en.wikipedia.org/api/rest_v1/feed/onthisday/events/%02d/%02d".format(date.monthValue, date.dayOfMonth)

    /** "On this day in 1983: …" from the feed's JSON, his topics' first. Pure, for the JVM tests. */
    fun pick(json: String, topics: List<NewsBrief.Topic>): String? {
        val events = JSONObject(json).optJSONArray("events") ?: return null
        val all = (0 until events.length()).map { events.getJSONObject(it) }.map { it.optInt("year") to it.optString("text").trim() }.filter { it.second.length in 20..240 }
        if (all.isEmpty()) return null
        val mine = all.filter { (_, t) -> topics.any { it.words.containsMatchIn(t) } }
        val (year, text) = (mine.ifEmpty { all }).maxByOrNull { it.first } ?: return null
        return "On this day in $year: $text"
    }
}
