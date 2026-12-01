package com.jarvis.app.ai

import android.content.Context
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The weather for his town, as the screen and the planner read it (Open-Meteo, 2026-10-08). */
@Serializable
data class Weather(
    val at: Long,
    val nowC: Double?,
    val now: String?,
    val todayMinC: Double?,
    val todayMaxC: Double?,
    /** The highest chance of rain in the next three hours, percent. */
    val rainNext3h: Int?,
    val rainToday: Int?,
    val tomorrowMinC: Double?,
    val tomorrowMaxC: Double?,
    val rainTomorrow: Int?,
    /** The next day's hours with their chance of rain (2026-10-29, Brian: "they do say the exact time there's high chances of rain, so say when"). */
    val rainHours: List<RainHour> = emptyList(),
) {
    /**
     * When it is most likely to rain (2026-10-29), from the hours ahead: "rain likely 15:00–17:00, peak 92% at 16:00", or
     * "rain possible around 16:00 (35%)". Null with no hourly forecast or no chance worth saying.
     */
    fun rainWhen(nowMs: Long, zone: java.time.ZoneId): String? {
        val ahead = rainHours.filter { it.at >= nowMs - 30 * 60_000L && it.at <= nowMs + 18 * 3_600_000L }.sortedBy { it.at }
        if (ahead.isEmpty()) return null
        fun hm(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).let { "%02d:%02d".format(it.hour, it.minute) }
        val start = ahead.indexOfFirst { it.pct >= LIKELY }
        if (start >= 0) {
            val run = ahead.drop(start).takeWhile { it.pct >= LIKELY }
            val peak = run.maxBy { it.pct }
            val until = hm(run.last().at + 3_600_000L)
            return "rain likely ${hm(run.first().at)}–$until, peak ${peak.pct}% at ${hm(peak.at)}"
        }
        val top = ahead.maxBy { it.pct }
        return if (top.pct >= POSSIBLE) "rain possible around ${hm(top.at)} (${top.pct}%)" else null
    }

    /** "21° partly cloudy · rain 70% in the next 3 h" — the line the screen shows. */
    fun line(): String =
        buildList {
            nowC?.let { add("${it.toInt()}°" + (now?.let { n -> " $n" } ?: "")) }
            rainNext3h?.takeIf { it >= 30 }?.let { add("rain $it% in the next 3 h") }
                ?: rainToday?.let { add("rain $it% today") }
        }.joinToString(" · ")

    /**
     * Today's forecast for the brief, every morning (2026-10-19, Brian: "the brief should have today's weather forecast"):
     * "Today 14–24°, partly cloudy now, rain 71% — take an umbrella". Only the parts the forecast has.
     */
    fun todayLine(): String? {
        val range = if (todayMinC != null && todayMaxC != null) "${todayMinC.toInt()}–${todayMaxC.toInt()}°" else nowC?.let { "${it.toInt()}° now" }
        val sky = now?.let { "$it now" }?.takeIf { range?.endsWith("now") != true }
        val rain =
            when {
                (rainNext3h ?: 0) >= 60 -> "rain likely soon ($rainNext3h% in the next 3 h) — take an umbrella"
                (rainToday ?: 0) >= 50 -> "rain likely later ($rainToday%) — take an umbrella"
                (rainToday ?: 0) >= 30 -> "rain possible ($rainToday%)"
                rainToday != null -> "little chance of rain ($rainToday%)"
                else -> null
            }
        val parts = listOfNotNull(range, sky, rainWhen(System.currentTimeMillis(), java.time.ZoneId.systemDefault())?.let { w -> if ((rainToday ?: 0) >= 50) "$w — take an umbrella" else w } ?: rain)
        return if (parts.isEmpty()) null else "Today " + parts.joinToString(", ")
    }

    /** For the morning: rain worth an umbrella today, else null (2026-10-09: "weather prediction and warnings"). */
    fun morningLine(): String? =
        when {
            (rainNext3h ?: 0) >= 60 -> "Rain likely soon ($rainNext3h% in the next 3 h) — take an umbrella"
            (rainToday ?: 0) >= 50 -> "Rain likely later today ($rainToday%) — take an umbrella"
            (rainToday ?: 0) >= 30 -> "Rain possible today ($rainToday%) — an umbrella won't hurt"
            else -> null
        }

    /** The answer to "will it rain", from the forecast. */
    fun rainAnswer(): String =
        when {
            (rainNext3h ?: 0) >= 60 -> "Likely — $rainNext3h% chance of rain in the next 3 hours. Carry an umbrella."
            (rainNext3h ?: 0) >= 30 -> "Maybe — $rainNext3h% chance in the next 3 hours."
            (rainToday ?: 0) >= 50 -> "Not right now, but $rainToday% chance later today."
            else -> "Unlikely — ${rainToday ?: 0}% chance today." + (rainTomorrow?.takeIf { it >= 50 }?.let { " Tomorrow: $it%." } ?: "")
        } + (nowC?.let { " It's ${it.toInt()}° now." } ?: "")
}

/**
 * The forecast, fetched in the background when the phone has internet and kept for when it has
 * not. The point sent is rounded to a tenth of a degree (~10 km): his town, never his spot.
 */
object WeatherBook {
    private const val PREFS = "jarvis_weather"
    private const val KEY = "last"
    const val STALE_MS = 60 * 60_000L
    private val json = Json { ignoreUnknownKeys = true }

    fun cached(context: Context): Weather? =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(Weather.serializer(), it) } }.getOrNull()

    private fun save(context: Context, w: Weather) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(Weather.serializer(), w)).apply()

    /** How old a forecast may be and still be shown: an old "rain" stayed on screen for two days (2026-12-01). */
    const val SHOW_MS = 3 * 60 * 60_000L

    /** The cached forecast if it is recent enough to show; null otherwise. */
    fun current(context: Context, nowMs: Long = System.currentTimeMillis()): Weather? = cached(context)?.takeIf { nowMs - it.at in 0..SHOW_MS }

    /**
     * The cached forecast, refreshed first when it is stale and the phone is online. With no fix now, the last place a
     * forecast was fetched for is used (his town, rounded), so a phone indoors all day still refreshes (2026-12-01).
     */
    suspend fun fresh(context: Context, lat: Double?, lon: Double?, nowMs: Long = System.currentTimeMillis()): Weather? {
        val have = cached(context)
        if (have != null && nowMs - have.at < STALE_MS) return have
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val la = lat ?: prefs.getString("lat", null)?.toDoubleOrNull()
        val lo = lon ?: prefs.getString("lon", null)?.toDoubleOrNull()
        if (la == null || lo == null) return have
        if (lat != null && lon != null) prefs.edit().putString("lat", "%.1f".format(Locale.ROOT, lat)).putString("lon", "%.1f".format(Locale.ROOT, lon)).apply()
        return fetch(la, lo, nowMs)?.also { save(context, it) } ?: have
    }

    suspend fun fetch(lat: Double, lon: Double, nowMs: Long = System.currentTimeMillis()): Weather? =
        withContext(Dispatchers.IO) {
            runCatching {
                val la = "%.1f".format(Locale.ROOT, lat)
                val lo = "%.1f".format(Locale.ROOT, lon)
                val body =
                    BrainTools.getText(
                        "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo&current=temperature_2m,weather_code,precipitation" +
                            "&hourly=precipitation_probability,precipitation&forecast_hours=24&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum&forecast_days=2&timezone=auto",
                    )
                parse(body, nowMs)
            }.getOrNull()
        }

    fun parse(body: String, nowMs: Long): Weather {
        val o = Json.parseToJsonElement(body) as JsonObject
        val cur = o["current"] as? JsonObject
        val daily = o["daily"] as? JsonObject
        val hourly = o["hourly"] as? JsonObject
        fun num(e: Any?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        fun d(k: String, i: Int) = num((daily?.get(k) as? JsonArray)?.getOrNull(i))
        // A chance of rain counts only where rain is actually forecast (2026-12-01, Brian: "weather has been saying rain for two
        // days now without nothing"). Open-Meteo's probability is the share of model runs with ANY rain, so the Kenyan
        // highlands in the short rains read 60–90 % most afternoons while the amount forecast is a trace. An hour under
        // [TRACE_MM] is at most "possible"; a day under [DAY_MM] likewise. With no amounts in the answer, the chance stands.
        val mm = (hourly?.get("precipitation") as? JsonArray)?.map { num(it) }.orEmpty()
        val pcts = (hourly?.get("precipitation_probability") as? JsonArray)?.mapIndexed { i, e -> num(e)?.toInt()?.let { p -> weigh(p, mm.getOrNull(i), TRACE_MM) } }.orEmpty()
        val next3 = pcts.take(3).filterNotNull().maxOrNull()
        // Each hour's start, in the forecast's own offset (timezone=auto gives local times and the offset).
        val offset = java.time.ZoneOffset.ofTotalSeconds(num(o["utc_offset_seconds"])?.toInt() ?: 0)
        val times = (hourly?.get("time") as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val hours =
            times.zip(pcts).mapNotNull { (t, p) ->
                val at = t?.let { runCatching { java.time.LocalDateTime.parse(it).toInstant(offset).toEpochMilli() }.getOrNull() } ?: return@mapNotNull null
                RainHour(at, p ?: return@mapNotNull null)
            }
        return Weather(
            at = nowMs,
            nowC = num(cur?.get("temperature_2m")),
            // "Rain" now only when rain is falling in the model's current hour; a rain code with no amount is cloud.
            now = num(cur?.get("weather_code"))?.toInt()?.let { code -> WMO[code]?.let { w -> if (kind(w) in setOf("rain", "storm") && (num(cur?.get("precipitation")) ?: 1.0) < TRACE_MM) "cloudy" else w } },
            todayMinC = d("temperature_2m_min", 0),
            todayMaxC = d("temperature_2m_max", 0),
            rainNext3h = next3,
            rainToday = d("precipitation_probability_max", 0)?.toInt()?.let { weigh(it, d("precipitation_sum", 0), DAY_MM) },
            tomorrowMinC = d("temperature_2m_min", 1),
            tomorrowMaxC = d("temperature_2m_max", 1),
            rainTomorrow = d("precipitation_probability_max", 1)?.toInt()?.let { weigh(it, d("precipitation_sum", 1), DAY_MM) },
            rainHours = hours,
        )
    }

    /** A chance of rain, at most "possible" when the amount forecast is under [floor] mm. */
    internal fun weigh(pct: Int, mm: Double?, floor: Double): Int = if (mm != null && mm < floor) minOf(pct, POSSIBLE - 5) else pct

    private const val TRACE_MM = 0.3
    private const val DAY_MM = 1.0

    /** The word for the icon: sun, partly, cloud, fog, rain, storm; blank with nothing known. */
    fun kind(now: String?): String {
        val n = now?.lowercase() ?: return ""
        return when {
            "thunder" in n -> "storm"
            listOf("rain", "drizzle", "shower").any { it in n } -> "rain"
            "fog" in n -> "fog"
            "overcast" in n -> "cloud"
            "partly" in n -> "partly"
            "clear" in n -> "sun"
            else -> "cloud"
        }
    }

    private val WMO =
        mapOf(0 to "clear", 1 to "mostly clear", 2 to "partly cloudy", 3 to "overcast", 45 to "fog", 48 to "fog", 51 to "drizzle", 53 to "drizzle", 55 to "drizzle",
            61 to "light rain", 63 to "rain", 65 to "heavy rain", 80 to "showers", 81 to "showers", 82 to "heavy showers", 95 to "thunderstorm", 96 to "thunderstorm", 99 to "thunderstorm")
}

/** One hour's chance of rain, from its start. */
@Serializable
data class RainHour(val at: Long, val pct: Int)

private const val LIKELY = 50
private const val POSSIBLE = 30
