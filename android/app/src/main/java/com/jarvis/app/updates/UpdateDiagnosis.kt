package com.jarvis.app.updates

/**
 * What the update check actually found — as a diagnosis, not a yes/no.
 *
 * "Jarvis is up to date." was shown for every outcome that was not an offered
 * update: a healthy check, a server whose release sync had died, a check that
 * never completed, and an answer cached days earlier. Four different situations,
 * one reassuring sentence, and the only one the user could act on was invisible.
 * That is how a stalled pipeline went unnoticed for weeks — the UI was not
 * lying, it simply had no vocabulary for being broken.
 *
 * So every path ends in a named outcome, and only one of them means "nothing to
 * do". The rule this file exists to enforce: an answer that could not be
 * obtained, or that is too old to trust, is never rendered as good news.
 *
 * Deliberately free of Android types so it can be tested on the JVM. The
 * decision is the part that was wrong; it should not need a device to prove.
 */
object UpdateDiagnosis {

    /** The only channel a published release comes from — the OTA job runs on main. */
    const val RELEASE_CHANNEL = "main"

    /**
     * After this long, a cached answer is reported as stale rather than as fact.
     *
     * The sync task on the host runs every few minutes, so a day-old answer does
     * not mean "quiet", it means nothing has succeeded in a very long time. The
     * number is a judgement about how long silence stays plausible, not a
     * network timeout.
     */
    const val STALE_AFTER_MILLIS: Long = 24L * 60 * 60 * 1000

    enum class Outcome {
        /** A newer published build exists and may be installed. */
        UPDATE_AVAILABLE,

        /** Installed build matches what the server serves. The only good news. */
        CURRENT,

        /** The server offers something older than what is installed. */
        SERVER_BEHIND,

        /** The artifact was not built from main; it is not a release. */
        WRONG_CHANNEL,

        /** Unreachable, refused, or unparseable. No conclusion was reached. */
        CHECK_FAILED,

        /** The answer is real but too old to be presented as current. */
        STALE_CACHE,

        /** No check has ever completed on this install. */
        NEVER_CHECKED,
    }

    /** One update-service answer, already parsed. */
    data class Manifest(
        val versionCode: Int,
        val versionName: String,
        val channel: String,
        val gitSha: String,
        val serverAppVersion: String,
        val notes: String,
        val downloadUrl: String?,
        /** When this answer was obtained, not when it is being rendered. */
        val observedAtMillis: Long,
    )

    data class Report(
        val outcome: Outcome,
        val installedVersionName: String,
        val installedVersionCode: Int,
        val availableVersionName: String?,
        val availableVersionCode: Int?,
        val channel: String?,
        val backendVersion: String?,
        val lastCheckMillis: Long?,
        val ageMillis: Long?,
        val missingFeatures: List<String>,
        val headline: String,
        val detail: String,
        /** Whether the Update button should be offered at all. */
        val offerUpdate: Boolean,
    ) {
        /** True for everything the user may need to act on. */
        val needsAttention: Boolean
            get() = outcome != Outcome.CURRENT && outcome != Outcome.UPDATE_AVAILABLE
    }

    /**
     * Diagnose one check.
     *
     * @param manifest the parsed answer, or null when no answer was obtained.
     * @param failure why no answer was obtained; null means none was attempted.
     * @param nowMillis the current clock, injected so staleness is testable.
     */
    fun diagnose(
        installedVersionCode: Int,
        installedVersionName: String,
        manifest: Manifest?,
        failure: String? = null,
        nowMillis: Long,
        missingFeatures: List<String> = emptyList(),
    ): Report {
        val age = manifest?.let { nowMillis - it.observedAtMillis }

        // 1. No answer at all. Reported as a failure even when a previous answer
        //    is still on screen — the previous answer is not evidence about now.
        if (manifest == null) {
            val failed = failure != null
            return Report(
                outcome = if (failed) Outcome.CHECK_FAILED else Outcome.NEVER_CHECKED,
                installedVersionName = installedVersionName,
                installedVersionCode = installedVersionCode,
                availableVersionName = null,
                availableVersionCode = null,
                channel = null,
                backendVersion = null,
                lastCheckMillis = null,
                ageMillis = null,
                missingFeatures = missingFeatures,
                headline = if (failed) "Update check failed" else "Never checked",
                detail =
                    if (failed) {
                        "Could not reach the update service: " + failure +
                            ". This is not the same as being up to date."
                    } else {
                        "No update check has completed on this install yet."
                    },
                offerUpdate = false,
            )
        }

        // 2. Not a release. An artifact from any other ref has the same shape as
        //    a published build, so the label is the only thing separating them.
        //    An older server omits the field entirely; a blank channel is
        //    unknown provenance, not wrong provenance, so it is allowed through
        //    rather than condemned on missing evidence.
        if (manifest.channel.isNotBlank() && manifest.channel != RELEASE_CHANNEL) {
            return base(manifest, installedVersionCode, installedVersionName, age, missingFeatures)
                .copy(
                    outcome = Outcome.WRONG_CHANNEL,
                    headline = "Not a published release",
                    detail =
                        "The server is offering a build from " + manifest.channel +
                            ", not " + RELEASE_CHANNEL + ". A feature-branch artifact is " +
                            "not a release and will not be installed.",
                    offerUpdate = false,
                )
        }

        // 3. Too old to assert anything with. A cache that never expires can
        //    hide a newer build for ever, which is the exact failure this file
        //    exists to make impossible.
        if (age != null && age > STALE_AFTER_MILLIS) {
            return base(manifest, installedVersionCode, installedVersionName, age, missingFeatures)
                .copy(
                    outcome = Outcome.STALE_CACHE,
                    headline = "Update status is stale",
                    detail =
                        "This answer is " + (age / (60L * 60 * 1000)) + " hours old and no " +
                            "check has succeeded since. Check again before trusting it.",
                    offerUpdate = false,
                )
        }

        // 4. The ordinary comparison.
        return when {
            manifest.versionCode > installedVersionCode ->
                base(manifest, installedVersionCode, installedVersionName, age, missingFeatures)
                    .copy(
                        outcome = Outcome.UPDATE_AVAILABLE,
                        headline = "Version " + manifest.versionName + " is ready",
                        detail = manifest.notes.ifBlank { "A newer build is available." },
                        offerUpdate = manifest.downloadUrl != null,
                    )

            manifest.versionCode < installedVersionCode ->
                base(manifest, installedVersionCode, installedVersionName, age, missingFeatures)
                    .copy(
                        outcome = Outcome.SERVER_BEHIND,
                        headline = "Server is behind this app",
                        detail =
                            "The server offers " + manifest.versionName + " (" +
                                manifest.versionCode + ") but " + installedVersionName + " (" +
                                installedVersionCode + ") is installed. The release sync on " +
                                "the host has stopped; nothing will be offered until it runs.",
                        offerUpdate = false,
                    )

            else ->
                base(manifest, installedVersionCode, installedVersionName, age, missingFeatures)
                    .copy(
                        outcome = Outcome.CURRENT,
                        headline = "Up to date",
                        detail = "Installed build matches the published release.",
                        offerUpdate = false,
                    )
        }
    }

    private fun base(
        manifest: Manifest,
        installedVersionCode: Int,
        installedVersionName: String,
        age: Long?,
        missingFeatures: List<String>,
    ): Report =
        Report(
            outcome = Outcome.CURRENT,
            installedVersionName = installedVersionName,
            installedVersionCode = installedVersionCode,
            availableVersionName = manifest.versionName,
            availableVersionCode = manifest.versionCode,
            channel = manifest.channel.ifBlank { "unknown" },
            backendVersion = manifest.serverAppVersion.ifBlank { "unknown" },
            lastCheckMillis = manifest.observedAtMillis,
            ageMillis = age,
            missingFeatures = missingFeatures,
            headline = "",
            detail = "",
            offerUpdate = false,
        )
}
