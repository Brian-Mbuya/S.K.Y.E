package com.jarvis.app.places

import com.jarvis.app.brain.MapLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A Maps link to the place it points at (2026-09-28). A full link holds the coordinates;
 * a short one (maps.app.goo.gl) is followed, redirect by redirect, to the full one. It asks
 * Google for the address it redirects to, never for anything about him.
 */
object MapLinkResolver {
    private const val HOPS = 6

    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build() }

    suspend fun resolve(shared: String): MapLinks.Found? =
        withContext(Dispatchers.IO) {
            MapLinks.parse(shared)
                ?: MapLinks.shortLink(shared)?.let { url -> follow(url)?.let { full -> MapLinks.parse(full)?.let { it.copy(name = MapLinks.name(shared) ?: it.name) } } }
        }

    private fun follow(start: String): String? {
        var url = start
        repeat(HOPS) {
            val next =
                runCatching {
                    http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) Jarvis").get().build()).execute().use { r ->
                        if (r.isRedirect) r.header("Location")?.let { loc -> r.request.url.resolve(loc)?.toString() } else null
                    }
                }.getOrNull() ?: return url.takeIf { MapLinks.parse(it) != null }
            url = next
            if (MapLinks.parse(url) != null) return url
        }
        return url.takeIf { MapLinks.parse(it) != null }
    }
}
