package com.jarvis.app.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.jarvis.app.BuildConfig
import com.jarvis.app.settings.SettingsStore
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
private data class UpdateManifest(
    val available: Boolean,
    @SerialName("version_code") val versionCode: Int,
    @SerialName("version_name") val versionName: String,
    val sha256: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    val notes: String = "",
    @SerialName("download_url") val downloadUrl: String? = null,
    // The server has distinguished current / update_available / server_behind
    // since the endpoint was written. The app parsed none of it and rendered
    // every non-update as "up to date", which threw the diagnosis away at the
    // last possible moment. These defaults keep an older server working.
    val status: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val channel: String = "",
    @SerialName("git_sha") val gitSha: String = "",
    @SerialName("server_app_version") val serverAppVersion: String = "",
)

data class AppUpdate(
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
    val downloadUrl: String,
)

data class UpdateUiState(
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val available: AppUpdate? = null,
    val message: String = "",
    /**
     * The full diagnosis. Null only before the first check has been attempted.
     *
     * [message] remains for transient progress ("Downloading update…"); the
     * verdict lives here, where it has a name rather than a mood.
     */
    val report: UpdateDiagnosis.Report? = null,
)

class UpdateManager(
    private val context: Context,
    private val settingsStore: SettingsStore,
    /**
     * Which tools this build expects that the server does not serve.
     *
     * Asked at the same moment as the version check because they are the same
     * question — "is what I am talking to new enough?" — and answering them on
     * different screens is why a phone months ahead of its backend looked
     * healthy from Settings. Failure is not fatal: an unreachable server has
     * already been reported by the check itself.
     */
    private val featureProbe: suspend () -> List<String> = { emptyList() },
) {
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS) // room for the multi-MB APK download
            .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state

    suspend fun check() {
        if (_state.value.checking || _state.value.downloading) return
        _state.value = _state.value.copy(checking = true, message = "Checking for updates…")
        try {
            val baseUrl = settingsStore.baseUrl.first().trimEnd('/')
            val request =
                Request.Builder()
                    .url("$baseUrl/app/update/check?version_code=${BuildConfig.VERSION_CODE}")
                    .get()
                    .build()
            val manifest =
                withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            error("Update service returned ${response.code}")
                        }
                        json.decodeFromString<UpdateManifest>(
                            response.body?.string() ?: error("Empty update response")
                        )
                    }
                }
            val missing = runCatching { featureProbe() }.getOrDefault(emptyList())
            val report =
                UpdateDiagnosis.diagnose(
                    installedVersionCode = BuildConfig.VERSION_CODE,
                    installedVersionName = BuildConfig.VERSION_NAME,
                    manifest =
                        UpdateDiagnosis.Manifest(
                            versionCode = manifest.versionCode,
                            versionName = manifest.versionName,
                            channel = manifest.channel,
                            gitSha = manifest.gitSha,
                            serverAppVersion = manifest.serverAppVersion,
                            notes = manifest.notes,
                            downloadUrl = manifest.downloadUrl,
                            observedAtMillis = System.currentTimeMillis(),
                        ),
                    nowMillis = System.currentTimeMillis(),
                    missingFeatures = missing,
                )
            // The download is offered only when the diagnosis says so. Version
            // arithmetic alone is not enough: a build from the wrong channel can
            // carry a higher version code and must still be refused.
            val update =
                if (report.offerUpdate && manifest.downloadUrl != null) {
                    AppUpdate(
                        manifest.versionCode,
                        manifest.versionName,
                        manifest.sha256,
                        manifest.sizeBytes,
                        manifest.notes,
                        if (manifest.downloadUrl.startsWith("http")) {
                            manifest.downloadUrl
                        } else {
                            "$baseUrl/${manifest.downloadUrl.trimStart('/')}"
                        },
                    )
                } else {
                    null
                }
            _state.value = UpdateUiState(available = update, report = report, message = "")
        } catch (exc: Exception) {
            // Cancelled is not failed (2026-09-29): a tick replaced mid-check filed "Job was
            // cancelled" as a failed check, and the watchdog chased it all morning.
            if (exc is kotlinx.coroutines.CancellationException) {
                _state.value = _state.value.copy(checking = false, message = "")
                throw exc
            }
            // A failed check is its own state, never silence and never "up to
            // date". Whatever was on screen before is replaced by the reason.
            _state.value =
                UpdateUiState(
                    report =
                        UpdateDiagnosis.diagnose(
                            installedVersionCode = BuildConfig.VERSION_CODE,
                            installedVersionName = BuildConfig.VERSION_NAME,
                            manifest = null,
                            failure = exc.message ?: exc::class.java.simpleName,
                            nowMillis = System.currentTimeMillis(),
                        ),
                    message = "",
                )
        }
    }

    suspend fun downloadAndInstall() {
        val update = _state.value.available ?: return
        if (_state.value.downloading) return
        _state.value = _state.value.copy(downloading = true, message = "Downloading update…")
        try {
            val directory = File(context.cacheDir, "updates").apply { mkdirs() }
            val destination = File(directory, "jarvis-update.apk")
            val request = Request.Builder().url(update.downloadUrl).get().build()
            withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("Download returned ${response.code}")
                    response.body?.byteStream()?.use { input ->
                        destination.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Empty APK download")
                }
                if (destination.length() != update.sizeBytes) error("Downloaded APK has the wrong size")
                val digest =
                    destination.inputStream().use { input ->
                        val hash = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            hash.update(buffer, 0, read)
                        }
                        hash.digest().joinToString("") { "%02x".format(it) }
                    }
                if (!digest.equals(update.sha256, ignoreCase = true)) {
                    destination.delete()
                    error("Downloaded APK failed integrity verification")
                }
            }

            // Android refuses to install over an app signed by a different key
            // and reports only "package conflicts with an existing package".
            // Say what is actually wrong instead of handing that to the user.
            when (val signer = ApkSignerCheck.verify(context, destination.absolutePath)) {
                is ApkSignerCheck.Result.Mismatch -> {
                    destination.delete()
                    _state.value =
                        _state.value.copy(downloading = false, message = signer.message)
                    return
                }
                is ApkSignerCheck.Result.Unknown -> {
                    // The check is a courtesy, not a gate. Carry on and let the
                    // installer decide.
                    _state.value =
                        _state.value.copy(message = "Could not verify the signature (${signer.reason}).")
                }
                ApkSignerCheck.Result.Match -> Unit
            }

            if (!context.packageManager.canRequestPackageInstalls()) {
                _state.value =
                    _state.value.copy(
                        downloading = false,
                        message = "Allow Jarvis to install updates, then tap Update again.",
                    )
                context.startActivity(
                    Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        )
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }

            val apkUri =
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.updates",
                    destination,
                )
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apkUri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            _state.value = _state.value.copy(downloading = false, message = "Ready to install.")
        } catch (exc: Exception) {
            _state.value =
                _state.value.copy(
                    downloading = false,
                    message = "Update failed: ${exc.message}",
                )
        }
    }
}
