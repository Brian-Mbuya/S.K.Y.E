package com.jarvis.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.BuildConfig
import com.jarvis.app.data.sync.ServerFeatures
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * @param onOpenSetup opens semester setup, which lives here now.
 *
 * Setup used to sit in Study's top bar next to Library, one tap from every
 * study session, for a screen that is touched once a semester. Rarely-used
 * configuration belongs behind the gear, next to the other things you change
 * and then forget about.
 */
@Composable
fun SettingsScreen(onOpenSetup: () -> Unit = {}) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: SettingsViewModel =
        viewModel(factory = viewModelFactory { initializer { SettingsViewModel(app.container) } })
    val state by vm.state.collectAsState()
    val updateState by app.container.updates.state.collectAsState()
    val scope = rememberCoroutineScope()

    Column(
        modifier =
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Connection", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = state.baseUrl,
            onValueChange = vm::onBaseUrlChange,
            label = { Text("Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.token,
            onValueChange = vm::onTokenChange,
            label = { Text("Access token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Get the token on the server: docker compose exec server " +
                "uv run python -m scripts.mint_token",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.saved) "Saved" else "Save")
        }
        OutlinedButton(
            onClick = vm::checkConnection,
            enabled = !state.checking,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (state.checking) "Checking…" else "Check connection")
        }
        if (state.status.isNotEmpty()) {
            Text(state.status, style = MaterialTheme.typography.bodyMedium)
        }

        Text("Semester", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = onOpenSetup, modifier = Modifier.fillMaxWidth()) {
            Text("Units, timetable and semester dates")
        }

        Text("App updates", style = MaterialTheme.typography.titleMedium)

        // Everything the check compared, always on screen. The point is that a
        // wrong answer should be arguable: if the numbers here disagree with
        // what was published, that is visible without a log.
        Text(
            "Installed  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.bodyMedium,
        )
        val report = updateState.report
        if (report != null) {
            Text(report.headline, style = MaterialTheme.typography.titleSmall)
            Text(report.detail, style = MaterialTheme.typography.bodySmall)
            Text(
                "Available  " +
                    (report.availableVersionName ?: "unknown") +
                    " (" + (report.availableVersionCode?.toString() ?: "—") + ")",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Channel  ${report.channel ?: "unknown"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Backend  ${report.backendVersion ?: "unknown"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Last successful check  " +
                    (report.lastCheckMillis?.let {
                        DateFormat.getDateTimeInstance().format(Date(it))
                    } ?: "never"),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                if (report.missingFeatures.isEmpty()) {
                    "Backend features  all expected features served"
                } else {
                    "Backend features  " + ServerFeatures.describe(report.missingFeatures)
                },
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(
                "No update check has run yet on this install.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        OutlinedButton(
            onClick = { scope.launch { app.container.updates.check() } },
            enabled = !updateState.checking && !updateState.downloading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (updateState.checking) "Checking…" else "Check for updates")
        }
        updateState.available?.let { update ->
            Text(
                "What's new in ${update.versionName}",
                style = MaterialTheme.typography.titleSmall,
            )
            if (update.notes.isNotBlank()) {
                Text(update.notes, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = { scope.launch { app.container.updates.downloadAndInstall() } },
                enabled = !updateState.downloading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (updateState.downloading) "Downloading…" else "Update Jarvis")
            }
        }
        if (updateState.message.isNotEmpty()) {
            Text(updateState.message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
