package com.jarvis.app.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(
    name = "settings",
    // A file half-written when the phone died (seen 2026-11-23: "invalid tag (zero)") starts fresh; never a crash at every open.
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { androidx.datastore.preferences.core.emptyPreferences() },
)

/** Persistent app settings: the runtime-configurable backend URL and the JWT. */
class SettingsStore(private val context: Context) {
    private val baseUrlKey = stringPreferencesKey("base_url")
    private val tokenKey = stringPreferencesKey("jwt")
    private val conversationKey = stringPreferencesKey("conversation_id")

    val baseUrl: Flow<String> =
        context.dataStore.data.map { preferences ->
            preferences[baseUrlKey]
                ?.takeUnless {
                    it.isBlank() || it == LEGACY_EMULATOR_BASE_URL || it.trimEnd('/') == OLD_NODE_BASE_URL.trimEnd('/')
                }
                ?: DEFAULT_BASE_URL
        }
    val token: Flow<String> = context.dataStore.data.map { it[tokenKey] ?: "" }

    /**
     * The chat the user was last in.
     *
     * Held here rather than in the view model because the point is to survive
     * the process being killed: coming back to a half-finished conversation is
     * the whole reason the server persists one.
     */
    val conversationId: Flow<String> = context.dataStore.data.map { it[conversationKey] ?: "" }

    suspend fun setBaseUrl(url: String) {
        context.dataStore.edit { it[baseUrlKey] = url }
    }

    suspend fun setToken(value: String) {
        context.dataStore.edit { it[tokenKey] = value }
        ServerLink.set(context, value.isNotBlank())
    }

    companion object {
        // The home server, given at build time (JARVIS_SERVER_URL; 2026-12-01). A public build has none: Skye runs on the
        // phone alone until a server is set in Settings.
        val DEFAULT_BASE_URL: String = com.jarvis.app.BuildConfig.SERVER_URL
        private const val LEGACY_EMULATOR_BASE_URL = "http://10.0.2.2:8000"
        private const val OLD_NODE_BASE_URL = "https://old-server.example.ts.net/"
    }
}
