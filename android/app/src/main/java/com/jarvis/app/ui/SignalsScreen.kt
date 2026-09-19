package com.jarvis.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ConsentIn
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.BatteryWorker
import com.jarvis.app.ui.theme.JarvisColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SignalsUiState(
    val batteryEnabled: Boolean = false,
    val lastReading: BatteryReading? = null,
    val lastDrain: Double? = null,
    val consentError: String? = null,
)

/**
 * What Jarvis can see (ambient pivot, phase 3). Each row is a rule, not a
 * model, and each toggle is a consent the server records before a single
 * feature is accepted. Only the battery is built; the rest say so.
 */
class SignalsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SignalsUiState())
    val state: StateFlow<SignalsUiState> = _state

    init {
        viewModelScope.launch {
            container.sensors.batteryEnabled.collect { on -> _state.value = _state.value.copy(batteryEnabled = on) }
        }
        viewModelScope.launch {
            container.sensors.lastReading.collect { r -> _state.value = _state.value.copy(lastReading = r) }
        }
        viewModelScope.launch {
            container.sensors.lastDrainPctPerHour.collect { d -> _state.value = _state.value.copy(lastDrain = d) }
        }
    }

    fun setBattery(context: Context, enabled: Boolean) {
        viewModelScope.launch {
            // Consent first: the server refuses the source until it is on record.
            val consented =
                runCatching {
                    val token = container.settings.token.first()
                    if (token.isBlank()) return@runCatching false
                    val api = container.api(container.settings.baseUrl.first())
                    api.putConsent(
                        "Bearer $token",
                        ConsentIn(
                            source = "device",
                            enabled = enabled,
                            purpose = "battery care: charge before class, unusual drain, unplug",
                        ),
                    )
                    true
                }
            container.sensors.setBatteryEnabled(enabled)
            val app = context.applicationContext
            if (enabled) {
                BatteryWorker.schedulePeriodic(app)
                BatteryWorker.enqueue(app)
            } else {
                BatteryWorker.cancel(app)
            }
            _state.value =
                _state.value.copy(
                    consentError =
                        if (consented.getOrDefault(false)) null
                        else "Saved on the phone; the Dell will be told when it is reachable."
                )
        }
    }
}

@Composable
fun SignalsScreen() {
    val app = LocalContext.current.applicationContext as JarvisApp
    val context = LocalContext.current
    val vm: SignalsViewModel =
        viewModel(factory = viewModelFactory { initializer { SignalsViewModel(app.container) } })
    val state by vm.state.collectAsState()

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Text("What Jarvis can see", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Each one is a rule, not a model. None of them touch the GPU.",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
            Spacer(Modifier.height(6.dp))
            SensorRow(
                name = "Battery",
                detail =
                    state.lastReading?.let { r ->
                        buildString {
                            append("${r.pct}% · ${if (r.charging) "charging" else "not charging"}")
                            state.lastDrain?.let { append(" · ${"%.0f".format(it)}%/hr") }
                            append(" · read ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.atMillis))}")
                        }
                    } ?: "Level, charge state, drain rate",
                on = state.batteryEnabled,
                onToggle = { vm.setBattery(context, !state.batteryEnabled) },
            )
            SensorRow("Wi-Fi network", "Name only — becomes a place. Not built yet.", on = false, onToggle = null)
            SensorRow("Screen time", "Which app, how long. Not built yet.", on = false, onToggle = null)
            SensorRow("M-Pesa notifications", "Spend totals, balance floor. Not built yet.", on = false, onToggle = null)
            state.consentError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = JarvisColors.Warn)
            }
        }
        Card {
            Text("Places", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Matched by Wi-Fi name once that sensor exists. No GPS, no coordinates stored — " +
                    "only the category (hostel, campus, library) ever leaves the phone.",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
        }
        Text(
            "Turn a signal on and Jarvis records the consent on the Dell before a single " +
                "reading is accepted. Turn it off and the readings stop at the phone.",
            style = MaterialTheme.typography.bodySmall,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(13.dp))
            .padding(14.dp)
    ) {
        content()
    }
}

@Composable
private fun SensorRow(name: String, detail: String, on: Boolean, onToggle: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onToggle != null) Modifier.clickable { onToggle() } else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (onToggle != null) JarvisColors.Text else JarvisColors.TextMuted,
            )
            Text(detail, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.width(40.dp)
                .height(23.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (on) JarvisColors.Ok.copy(alpha = 0.32f) else JarvisColors.Surface3),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                Modifier.padding(3.dp)
                    .size(17.dp)
                    .clip(CircleShape)
                    .background(if (on) JarvisColors.Ok else JarvisColors.TextFaint)
            )
        }
    }
}
