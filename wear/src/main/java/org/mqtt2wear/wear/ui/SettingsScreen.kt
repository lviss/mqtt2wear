package org.mqtt2wear.wear.ui

import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.input.RemoteInputIntentHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mqtt2wear.wear.PollInterval
import org.mqtt2wear.wear.alarm.AlarmScheduler
import org.mqtt2wear.wear.gomobile.TailscaleMqttFetcher
import org.mqtt2wear.wear.settings.Settings
import org.mqtt2wear.wear.settings.SettingsStore

/**
 * Single save path for every settings mutation: AlarmScheduler.scheduleNext/cancel was
 * previously only called from the "Enabled" chip's own onClick, so saving any other field
 * (auth key, host, topic, ...) never re-synced the alarm. If "Enabled" had been toggled on
 * before configuration was complete, [AlarmScheduler.cancel] ran once and nothing ever rearmed
 * it afterward -- the background poll silently never fired again even once configuration became
 * valid. Every save now re-derives the desired alarm state from the saved settings instead.
 */
private fun CoroutineScope.saveSettings(context: Context, store: SettingsStore, updated: Settings) {
    launch {
        store.update(updated)
        if (updated.enabled && updated.isConfigured) {
            AlarmScheduler.scheduleNext(context, 0)
        } else {
            AlarmScheduler.cancel(context)
        }
    }
}

private const val REMOTE_INPUT_KEY = "mqtt2wear_field"

@Composable
fun SettingsScreen(store: SettingsStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // The single source of truth, not a one-shot snapshot: DataStore is written from more than
    // just this screen's own UI actions now (SetSettingsReceiver, an adb-driven alternative to
    // RemoteInput -- see AGENTS.md), and a one-shot `LaunchedEffect(Unit) { ... }` read here
    // would never notice a write from anywhere else once this screen had already composed.
    val current by store.settings.collectAsState(initial = Settings())

    var exactAlarmGranted by remember { mutableStateOf(AlarmScheduler.canScheduleExactAlarms(context)) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var pendingField by remember { mutableStateOf<String?>(null) }

    // canScheduleExactAlarms is otherwise only read once, at first composition -- granting the
    // permission happens in a separate system Settings activity this screen never gets a direct
    // callback from, so without this the banner keeps telling the user to grant it even after
    // they just did.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarmGranted = AlarmScheduler.canScheduleExactAlarms(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val remoteInputLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val text = result.data?.let { RemoteInput.getResultsFromIntent(it) }
            ?.getCharSequence(REMOTE_INPUT_KEY)?.toString()
        val field = pendingField
        pendingField = null
        if (text == null || field == null) return@rememberLauncherForActivityResult

        val snapshot = current
        val updated = when (field) {
            "authKey" -> snapshot.copy(authKey = text)
            "controlUrl" -> snapshot.copy(controlUrl = text)
            "host" -> snapshot.copy(host = text)
            "port" -> snapshot.copy(port = text.toIntOrNull() ?: snapshot.port)
            "topic" -> snapshot.copy(topic = text)
            "username" -> snapshot.copy(username = text)
            "password" -> snapshot.copy(password = text)
            "jsonField" -> snapshot.copy(jsonField = text)
            "unitLabel" -> snapshot.copy(unitLabel = text)
            else -> snapshot
        }
        scope.saveSettings(context, store, updated)
    }

    fun launchRemoteInput(field: String, label: String) {
        pendingField = field
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(
            intent,
            listOf(RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel(label).build()),
        )
        remoteInputLauncher.launch(intent)
    }

    ScalingLazyColumn(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        item {
            Text("mqtt2wear", style = MaterialTheme.typography.title2)
        }

        if (!exactAlarmGranted) {
            item {
                SettingChip(
                    label = "Grant exact-alarm permission",
                    value = "needed for accurate timing",
                    onClick = {
                        context.startActivity(
                            Intent(
                                AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + context.packageName),
                            ),
                        )
                    },
                )
            }
        }

        item {
            SettingChip(
                label = "Enabled",
                value = if (current.enabled) "on" else "off",
                onClick = { scope.saveSettings(context, store, current.copy(enabled = !current.enabled)) },
            )
        }

        item {
            SettingChip(
                label = "Tailscale auth key",
                value = if (current.authKey.isBlank()) "not set" else "••••••••",
                onClick = { launchRemoteInput("authKey", "Tailscale auth key") },
            )
        }
        item {
            SettingChip(
                label = "Login server URL (Headscale)",
                value = current.controlUrl.ifBlank { "default (login.tailscale.com)" },
                onClick = { launchRemoteInput("controlUrl", "Login server URL") },
            )
        }
        item {
            SettingChip(
                label = "Broker host",
                value = current.host.ifBlank { "not set" },
                onClick = { launchRemoteInput("host", "Broker host") },
            )
        }
        item {
            SettingChip(
                label = "Port",
                value = current.port.toString(),
                onClick = { launchRemoteInput("port", "Port") },
            )
        }
        item {
            SettingChip(
                label = "Use TLS",
                value = if (current.useTls) "on" else "off",
                onClick = { scope.saveSettings(context, store, current.copy(useTls = !current.useTls)) },
            )
        }
        item {
            SettingChip(
                label = "Topic",
                value = current.topic.ifBlank { "not set" },
                onClick = { launchRemoteInput("topic", "Topic") },
            )
        }
        item {
            SettingChip(
                label = "Username (optional)",
                value = current.username.ifBlank { "not set" },
                onClick = { launchRemoteInput("username", "Username") },
            )
        }
        item {
            SettingChip(
                label = "Password (optional)",
                value = if (current.password.isBlank()) "not set" else "••••••••",
                onClick = { launchRemoteInput("password", "Password") },
            )
        }
        item {
            SettingChip(
                label = "JSON field (optional)",
                value = current.jsonField.ifBlank { "none -- plain text" },
                onClick = { launchRemoteInput("jsonField", "JSON field, e.g. battery.percent") },
            )
        }
        item {
            SettingChip(
                label = "Unit label",
                value = current.unitLabel.ifBlank { "none" },
                onClick = { launchRemoteInput("unitLabel", "Unit label, e.g. %") },
            )
        }
        item {
            SettingChip(
                label = "Poll interval",
                value = "${current.intervalMinutes}m",
                onClick = {
                    val next = PollInterval.entries
                        .map { it.minutes }
                        .let { it[(it.indexOf(current.intervalMinutes) + 1).mod(it.size)] }
                    scope.saveSettings(context, store, current.copy(intervalMinutes = next))
                },
            )
        }

        item {
            Chip(
                onClick = {
                    val toTest = current
                    scope.launch {
                        testing = true
                        testResult = null
                        testResult = try {
                            val value = withContext(Dispatchers.IO) { TailscaleMqttFetcher.fetchOnce(context, toTest) }
                            "Got \"$value${toTest.unitLabel}\""
                        } catch (e: Exception) {
                            "Failed: ${e.message}"
                        } finally {
                            testing = false
                        }
                    }
                },
                enabled = current.isConfigured && !testing,
                label = { Text(if (testing) "Testing..." else "Test now") },
                modifier = Modifier.fillMaxWidth(),
                colors = ChipDefaults.primaryChipColors(),
            )
        }

        testResult?.let { result ->
            item {
                Text(result, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SettingChip(label: String, value: String, onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        label = { Text(label) },
        secondaryLabel = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.fillMaxWidth(),
        colors = ChipDefaults.secondaryChipColors(),
    )
}
