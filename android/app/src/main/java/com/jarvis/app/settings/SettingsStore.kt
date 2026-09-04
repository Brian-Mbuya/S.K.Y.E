package com.jarvis.app.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

/** Persistent app settings: the runtime-configurable backend URL and the JWT. */
class SettingsStore(private val context: Context) {
    private val baseUrlKey = stringPreferencesKey("base_url")
    private val tokenKey = stringPreferencesKey("jwt")

    val baseUrl: Flow<String> = context.dataStore.data.map { it[baseUrlKey] ?: DEFAULT_BASE_URL }
    val token: Flow<String> = context.dataStore.data.map { it[tokenKey] ?: "" }

    suspend fun setBaseUrl(url: String) {
        context.dataStore.edit { it[baseUrlKey] = url }
    }

    suspend fun setToken(value: String) {
        context.dataStore.edit { it[tokenKey] = value }
    }

    companion object {
        // 10.0.2.2 is the Android emulator's alias for the host machine's localhost.
        const val DEFAULT_BASE_URL = "http://10.0.2.2:8000"
    }
}
