package com.jarvis.app.data.sync

import com.jarvis.app.data.local.CachedCapability
import com.jarvis.app.data.local.CachedConversation
import com.jarvis.app.data.local.CachedUnit
import com.jarvis.app.data.local.SurvivalDao
import com.jarvis.app.data.local.SyncStateDao
import com.jarvis.app.data.remote.JarvisApi
import java.time.OffsetDateTime

/**
 * Refresh the survival tables — units, recent conversations, capabilities.
 *
 * Kept out of any ViewModel because it is not one screen's concern: this is the
 * phone topping up what it must still know when the server is gone. Each domain
 * is refreshed independently and records its own success or failure, so one of
 * them being down never costs the other two — the point of a survival node is
 * that its parts fail separately.
 *
 * Nothing here throws. A survival refresh that can take the caller down with it
 * would be a refresh that makes the app *less* robust than not having it.
 */
class SurvivalSync(
    private val dao: SurvivalDao,
    private val sync: SyncStateDao,
) {

    suspend fun refresh(api: JarvisApi, auth: String) {
        refreshUnits(api, auth)
        refreshConversations(api, auth)
        refreshCapabilities(api, auth)
    }

    private suspend fun refreshUnits(api: JarvisApi, auth: String) {
        val at = System.currentTimeMillis()
        try {
            dao.replaceUnits(
                api.units(auth).map {
                    CachedUnit(
                        id = it.id,
                        code = it.code,
                        title = it.title,
                        semester = it.semester,
                        materialsCount = it.materialsCount,
                        questionsCount = it.questionsCount,
                        verifiedQuestions = it.verifiedQuestions,
                        attempts = it.attempts,
                        accuracy = it.accuracy,
                    )
                }
            )
            sync.recordSuccess(DOMAIN_UNITS, at)
        } catch (e: Exception) {
            sync.recordFailure(DOMAIN_UNITS, at, e.message)
        }
    }

    private suspend fun refreshConversations(api: JarvisApi, auth: String) {
        val at = System.currentTimeMillis()
        try {
            val rows =
                api.listConversations(auth).map {
                    CachedConversation(
                        id = it.id,
                        title = it.title,
                        messageCount = it.messageCount,
                        updatedAt = epochMillis(it.updatedAt),
                    )
                }
            dao.putConversations(rows)
            dao.pruneConversations(KEEP_CONVERSATIONS)
            sync.recordSuccess(DOMAIN_CONVERSATIONS, at)
        } catch (e: Exception) {
            sync.recordFailure(DOMAIN_CONVERSATIONS, at, e.message)
        }
    }

    private suspend fun refreshCapabilities(api: JarvisApi, auth: String) {
        val at = System.currentTimeMillis()
        try {
            dao.replaceCapabilities(
                api.capabilities(auth).states.map { (name, state) ->
                    CachedCapability(
                        name = name,
                        status = state.status,
                        reason = state.reason,
                        observedAt = epochMillis(state.observedAt),
                    )
                }
            )
            sync.recordSuccess(DOMAIN_CAPABILITIES, at)
        } catch (e: Exception) {
            sync.recordFailure(DOMAIN_CAPABILITIES, at, e.message)
        }
    }

    /** 0 rather than "now" for anything unparseable: a guessed time sorts wrongly. */
    private fun epochMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrDefault(0L)
    }

    private companion object {
        const val DOMAIN_UNITS = "units"
        const val DOMAIN_CONVERSATIONS = "conversations"
        const val DOMAIN_CAPABILITIES = "capabilities"
        const val KEEP_CONVERSATIONS = 20
    }
}
