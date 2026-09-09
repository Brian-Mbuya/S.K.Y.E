package com.jarvis.app.updates

import com.jarvis.app.updates.UpdateDiagnosis.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The update check must never answer "up to date" for a question it did not
 * manage to ask.
 *
 * Each test is named for the situation that used to be invisible. They exist
 * because a stalled release pipeline reported itself as health for weeks, and
 * nothing here is device-specific: the bug was in the decision, so the decision
 * is what is pinned.
 */
class UpdateDiagnosisTest {

    private val now = 1_700_000_000_000L

    private fun manifest(
        versionCode: Int = 100022,
        versionName: String = "0.1.22",
        channel: String = UpdateDiagnosis.RELEASE_CHANNEL,
        downloadUrl: String? = "/app/update/latest.apk",
        observedAtMillis: Long = now,
        serverAppVersion: String = "e28cef6",
    ) = UpdateDiagnosis.Manifest(
        versionCode = versionCode,
        versionName = versionName,
        channel = channel,
        gitSha = "deadbee",
        serverAppVersion = serverAppVersion,
        notes = "notes",
        downloadUrl = downloadUrl,
        observedAtMillis = observedAtMillis,
    )

    private fun diagnose(
        installed: Int,
        manifest: UpdateDiagnosis.Manifest?,
        failure: String? = null,
        nowMillis: Long = now,
    ) = UpdateDiagnosis.diagnose(
        installedVersionCode = installed,
        installedVersionName = "0.1.$installed",
        manifest = manifest,
        failure = failure,
        nowMillis = nowMillis,
    )

    @Test
    fun `a greater remote version offers an update`() {
        val report = diagnose(installed = 100022, manifest = manifest(versionCode = 100023))

        assertEquals(Outcome.UPDATE_AVAILABLE, report.outcome)
        assertTrue(report.offerUpdate)
        assertEquals(100023, report.availableVersionCode)
        assertEquals(100022, report.installedVersionCode)
    }

    @Test
    fun `an equal version reports current`() {
        val report = diagnose(installed = 100022, manifest = manifest(versionCode = 100022))

        assertEquals(Outcome.CURRENT, report.outcome)
        assertFalse(report.offerUpdate)
        assertFalse(report.needsAttention)
    }

    @Test
    fun `an older remote version does not downgrade, and says the sync is dead`() {
        val report = diagnose(installed = 100022, manifest = manifest(versionCode = 100019))

        assertEquals(Outcome.SERVER_BEHIND, report.outcome)
        assertFalse(report.offerUpdate)
        // The failure this whole exercise started from: the opposite of health
        // must not render as health.
        assertNotEquals(Outcome.CURRENT, report.outcome)
        assertTrue(report.needsAttention)
    }

    @Test
    fun `unreachable metadata reports a check failure, not up to date`() {
        val report = diagnose(installed = 100022, manifest = null, failure = "timeout")

        assertEquals(Outcome.CHECK_FAILED, report.outcome)
        assertFalse(report.offerUpdate)
        assertTrue(report.detail.contains("timeout"))
        assertTrue(report.detail.contains("not the same as being up to date"))
    }

    @Test
    fun `malformed metadata reports a check failure`() {
        val report =
            diagnose(installed = 100022, manifest = null, failure = "Unexpected JSON token")

        assertEquals(Outcome.CHECK_FAILED, report.outcome)
        assertFalse(report.offerUpdate)
    }

    @Test
    fun `an install that has never checked says so rather than claiming currency`() {
        val report = diagnose(installed = 100022, manifest = null, failure = null)

        assertEquals(Outcome.NEVER_CHECKED, report.outcome)
        assertFalse(report.offerUpdate)
    }

    @Test
    fun `cached metadata cannot indefinitely hide a newer build`() {
        val stale = manifest(versionCode = 100022, observedAtMillis = now)
        val muchLater = now + UpdateDiagnosis.STALE_AFTER_MILLIS + 1

        val fresh = diagnose(installed = 100022, manifest = stale, nowMillis = now)
        val aged = diagnose(installed = 100022, manifest = stale, nowMillis = muchLater)

        assertEquals(Outcome.CURRENT, fresh.outcome)
        // Same bytes, older clock: the answer stops being presentable as fact.
        assertEquals(Outcome.STALE_CACHE, aged.outcome)
        assertTrue(aged.needsAttention)
    }

    @Test
    fun `a feature-branch artifact is not confused with a published main release`() {
        val report =
            diagnose(
                installed = 100022,
                manifest = manifest(versionCode = 100099, channel = "codex/fix-deploy"),
            )

        assertEquals(Outcome.WRONG_CHANNEL, report.outcome)
        // Higher version code, and still refused: provenance beats arithmetic.
        assertFalse(report.offerUpdate)
        assertTrue(report.detail.contains("codex/fix-deploy"))
    }

    @Test
    fun `a manifest with no channel is treated as unknown provenance, not wrong`() {
        // Older servers predate the field. Missing evidence must not be read as
        // evidence of a problem, or every phone would refuse every release the
        // day this shipped.
        val report =
            diagnose(installed = 100022, manifest = manifest(versionCode = 100023, channel = ""))

        assertEquals(Outcome.UPDATE_AVAILABLE, report.outcome)
        assertEquals("unknown", report.channel)
    }

    @Test
    fun `the report always carries what it compared, so the user can check it`() {
        val report = diagnose(installed = 100022, manifest = manifest(versionCode = 100023))

        assertEquals(100022, report.installedVersionCode)
        assertEquals(100023, report.availableVersionCode)
        assertEquals("main", report.channel)
        assertEquals("e28cef6", report.backendVersion)
        assertEquals(now, report.lastCheckMillis)
    }

    @Test
    fun `an update is not offered when the server withheld a download url`() {
        val report =
            diagnose(
                installed = 100022,
                manifest = manifest(versionCode = 100023, downloadUrl = null),
            )

        assertEquals(Outcome.UPDATE_AVAILABLE, report.outcome)
        assertFalse(report.offerUpdate)
    }
}
