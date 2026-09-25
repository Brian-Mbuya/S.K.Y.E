package com.jarvis.app.sensors

/** A spot on the map the owner named. Within [radiusM] of it, he is there. */
data class NamedSpot(val label: String, val lat: Double, val lon: Double, val radiusM: Int, val place: String)

/** Great-circle distance, enough for "am I within 150 m of the spot I named". */
object Geo {
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a =
            Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }
}
