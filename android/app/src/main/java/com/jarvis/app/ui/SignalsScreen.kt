package com.jarvis.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ConsentIn
import com.jarvis.app.di.AppContainer
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.ui.theme.JarvisColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SignalsUiState(
    val enabled: Map<Sensor, Boolean> = emptyMap(),
    val lastReading: BatteryReading? = null,
    val lastDrain: Double? = null,
    val places: Map<String, String> = emptyMap(),
    val currentSsid: String? = null,
    val note: String? = null,
)

/** The place categories the server's rules know. Closed list, by design. */
private val PLACES = listOf("HOSTEL", "HOME", "CAMPUS", "LECTURE_HALL", "LIBRARY", "GYM", "TOWN")

/**
 * What Jarvis can see (ambient pivot, phase 3, under Full Context Mode).
 *
 * Each row is a rule, not a model. A toggle records the consent on the Dell
 * — a formality now, since ADR 0012 trusts this phone, but it is still the
 * row a revocation acts on — then schedules the sensor worker. Nothing here
 * grants an Android permission by itself: the OS shows its own dialogs.
 */
class SignalsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SignalsUiState())
    val state: StateFlow<SignalsUiState> = _state

    init {
        Sensor.entries.forEach { sensor ->
            viewModelScope.launch {
                container.sensors.enabled(sensor).collect { on ->
                    _state.value = _state.value.copy(enabled = _state.value.enabled + (sensor to on))
                }
            }
        }
        viewModelScope.launch {
            container.sensors.lastReading.collect { r -> _state.value = _state.value.copy(lastReading = r) }
        }
        viewModelScope.launch {
            container.sensors.lastDrainPctPerHour.collect { d -> _state.value = _state.value.copy(lastDrain = d) }
        }
        viewModelScope.launch {
            container.sensors.places.collect { p -> _state.value = _state.value.copy(places = p) }
        }
    }

    fun refreshNetwork(context: Context) {
        val ssid = Sensors.readWifi(context) { null }?.get("ssid")?.toString()?.trim('"')
        _state.value = _state.value.copy(currentSsid = ssid)
    }

    fun setSensor(context: Context, sensor: Sensor, on: Boolean) {
        viewModelScope.launch {
            val told =
                runCatching {
                        val token = container.settings.token.first()
                        if (token.isBlank()) return@runCatching false
                        val api = container.api(container.settings.baseUrl.first())
                        api.putConsent(
                            "Bearer $token",
                            ConsentIn(source = sensor.source, enabled = on, purpose = sensor.detail),
                        )
                        if (sensor == Sensor.WIFI) {
                            api.putConsent("Bearer $token", ConsentIn(source = "place", enabled = on, purpose = "Wi-Fi name → place"))
                        }
                        if (sensor == Sensor.NOTIFICATIONS) {
                            api.putConsent("Bearer $token", ConsentIn(source = "finance", enabled = on, purpose = "M-Pesa totals"))
                        }
                        true
                    }
                    .getOrDefault(false)
            container.sensors.setEnabled(sensor, on)
            val app = context.applicationContext
            if (Sensor.entries.any { container.sensors.isEnabled(it) }) {
                SensorWorker.schedulePeriodic(app)
                SensorWorker.enqueue(app)
            } else {
                SensorWorker.cancel(app)
            }
            _state.value =
                _state.value.copy(
                    note = if (told) null else "Saved on the phone; the Dell will be told when it is reachable."
                )
        }
    }

    fun setAll(context: Context, on: Boolean) {
        Sensor.entries.forEach { setSensor(context, it, on) }
    }

    fun namePlace(context: Context, place: String) {
        val ssid = _state.value.currentSsid ?: return
        viewModelScope.launch {
            container.sensors.setPlace(ssid, place)
            SensorWorker.enqueue(context.applicationContext)
        }
    }

    fun forgetPlace(ssid: String) {
        viewModelScope.launch { container.sensors.removePlace(ssid) }
    }
}

/**
 * Every grant the OS can give this app, and whether it has. [hint] is shown
 * under a grant that is off and needs a step Android hides: on 13+ a
 * sideloaded app's notification access is a "restricted setting" until the
 * owner allows it from the app's own info page.
 */
private data class Grant(
    val name: String,
    val granted: Boolean,
    val open: (Context) -> Unit,
    val hint: String? = null,
)

private fun grants(context: Context): List<Grant> {
    fun has(p: String) = Sensors.has(context, p)
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val battery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    val listener = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    val appSettings = { c: Context ->
        c.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
    return listOf(
        Grant("Notifications", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS), appSettings),
        Grant("Location (precise)", has(Manifest.permission.ACCESS_FINE_LOCATION), appSettings),
        Grant(
            "Location (in the background)",
            Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            appSettings,
        ),
        Grant("Physical activity", Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACTIVITY_RECOGNITION), appSettings),
        Grant("Calendar", has(Manifest.permission.READ_CALENDAR), appSettings),
        Grant("SMS (M-Pesa messages)", has(Manifest.permission.READ_SMS), appSettings),
        Grant("Bluetooth (wearable)", Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT), appSettings),
        Grant(
            "Usage access (screen time)",
            Sensors.usageAccessGranted(context),
            open = { c ->
                c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
        ),
        Grant(
            "Notification access (read them)",
            listener,
            open = { c ->
                c.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            hint =
                if (Build.VERSION.SDK_INT >= 33)
                    "Android 13 blocks this for apps installed outside the Play Store (\"Restricted " +
                        "setting\"). Once: long-press the Jarvis icon → App info → ⋮ (top right) → " +
                        "Allow restricted settings. Then tap here and switch Jarvis on."
                else null,
        ),
        Grant(
            "Unrestricted battery (Tecno kills background work)",
            battery,
            open = { c ->
                c.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
        ),
    )
}

private val RUNTIME_PERMISSIONS =
    buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
        }
    }

@Composable
fun SignalsScreen() {
    val app = LocalContext.current.applicationContext as JarvisApp
    val context = LocalContext.current
    val vm: SignalsViewModel =
        viewModel(factory = viewModelFactory { initializer { SignalsViewModel(app.container) } })
    val state by vm.state.collectAsState()
    var grantList by remember { mutableStateOf(grants(context)) }

    // Re-read the grants whenever the screen comes back from a system dialog.
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                grantList = grants(context)
                vm.refreshNetwork(context)
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { vm.refreshNetwork(context) }

    val backgroundLocation =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { grantList = grants(context) }
    val runtime =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            grantList = grants(context)
            // Android insists background location is asked for on its own, after fine.
            if (Build.VERSION.SDK_INT >= 29 && result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card {
            Text("Permissions", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Your phone, your assistant. Everything the OS can grant is asked for here; the " +
                    "system dialogs are Android's, not Jarvis's.",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { runtime.launch(RUNTIME_PERMISSIONS.toTypedArray()) },
                colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Accent, contentColor = JarvisColors.OnAccent),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Allow everything", fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(6.dp))
            grantList.forEach { grant ->
                Row(
                    Modifier.fillMaxWidth().then(if (grant.granted) Modifier else Modifier.clickable { grant.open(context) }).padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape).background(if (grant.granted) JarvisColors.Ok else JarvisColors.TextFaint)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(grant.name, Modifier.weight(1f), fontSize = 13.5.sp, color = JarvisColors.TextMuted)
                    Text(
                        if (grant.granted) "on" else "grant",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (grant.granted) JarvisColors.Ok else JarvisColors.Accent,
                    )
                }
                if (!grant.granted && grant.hint != null) {
                    Text(
                        grant.hint,
                        Modifier.padding(start = 18.dp, bottom = 6.dp),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = JarvisColors.TextFaint,
                    )
                }
            }
        }

        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "What Jarvis can see",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val allOn = Sensor.entries.all { state.enabled[it] == true }
                TextButton(onClick = { vm.setAll(context, !allOn) }) {
                    Text(if (allOn) "All off" else "All on", color = JarvisColors.Accent)
                }
            }
            Text(
                "Each one is a rule, not a model. None of them touch the GPU.",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
            Spacer(Modifier.height(6.dp))
            Sensor.entries.forEach { sensor ->
                val detail =
                    when (sensor) {
                        Sensor.BATTERY ->
                            state.lastReading?.let { r ->
                                buildString {
                                    append("${r.pct}% · ${if (r.charging) "charging" else "not charging"}")
                                    state.lastDrain?.let { append(" · ${"%.0f".format(it)}%/hr") }
                                    append(" · read ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.atMillis))}")
                                }
                            } ?: sensor.detail
                        Sensor.WIFI -> state.currentSsid?.let { "Now on $it" } ?: sensor.detail
                        else -> sensor.detail
                    }
                SensorRow(
                    name = sensor.title,
                    detail = detail,
                    on = state.enabled[sensor] == true,
                    onToggle = { vm.setSensor(context, sensor, state.enabled[sensor] != true) },
                )
            }
            state.note?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = JarvisColors.Warn)
            }
        }

        Card {
            Text("Places", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "A Wi-Fi name becomes a place. Name the network you are on now and Jarvis " +
                    "knows it once, forever.",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
            Spacer(Modifier.height(8.dp))
            state.places.forEach { (ssid, place) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(place, Modifier.width(110.dp), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
                    Text(ssid, Modifier.weight(1f), fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = JarvisColors.TextFaint)
                    Text("✕", Modifier.clickable { vm.forgetPlace(ssid) }.padding(4.dp), color = JarvisColors.TextFaint)
                }
            }
            val ssid = state.currentSsid
            if (ssid != null && ssid !in state.places) {
                Spacer(Modifier.height(6.dp))
                Text("This network ($ssid) is…", fontSize = 12.5.sp, color = JarvisColors.TextMuted)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PLACES.take(4).forEach { place -> PlaceChip(place) { vm.namePlace(context, place) } }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PLACES.drop(4).forEach { place -> PlaceChip(place) { vm.namePlace(context, place) } }
                }
            } else if (ssid == null) {
                Text(
                    "Not on Wi-Fi, or location is off — Android hides the network name without it.",
                    fontSize = 12.5.sp,
                    color = JarvisColors.TextFaint,
                )
            }
        }
    }
}

@Composable
private fun PlaceChip(place: String, onClick: () -> Unit) {
    Text(
        place.lowercase().replace('_', ' '),
        Modifier.clip(RoundedCornerShape(20.dp))
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        fontSize = 12.sp,
        color = JarvisColors.TextMuted,
    )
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
            Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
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
            Box(Modifier.padding(3.dp).size(17.dp).clip(CircleShape).background(if (on) JarvisColors.Ok else JarvisColors.TextFaint))
        }
    }
}
