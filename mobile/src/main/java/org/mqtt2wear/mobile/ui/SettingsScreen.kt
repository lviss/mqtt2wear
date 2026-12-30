package org.mqtt2wear.mobile.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mqtt2wear.common.PollInterval
import org.mqtt2wear.mobile.alarm.AlarmScheduler
import org.mqtt2wear.mobile.mqtt.MqttFetcher
import org.mqtt2wear.mobile.settings.Mqtt2WearSettings
import org.mqtt2wear.mobile.settings.SettingsRepository
import org.mqtt2wear.mobile.sync.WatchSync

@Composable
fun SettingsScreen(repository: SettingsRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var form by remember { mutableStateOf<Mqtt2WearSettings?>(null) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var exactAlarmGranted by remember { mutableStateOf(AlarmScheduler.canScheduleExactAlarms(context)) }

    LaunchedEffect(Unit) { form = repository.current() }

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

    val current = form ?: return

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("mqtt2wear", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Relays one MQTT topic to a Wear OS watch-face complication.",
            style = MaterialTheme.typography.bodyMedium,
        )

        if (!exactAlarmGranted) {
            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Exact-alarm permission needed for accurate poll timing on Android 12+.")
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + context.packageName),
                            ),
                        )
                    }) { Text("Grant permission") }
                }
            }
        }

        OutlinedTextField(
            value = current.host,
            onValueChange = { form = current.copy(host = it) },
            label = { Text("Broker host") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = current.port.toString(),
            onValueChange = { v -> form = current.copy(port = v.toIntOrNull() ?: current.port) },
            label = { Text("Port") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Use TLS", Modifier.weight(1f))
            Switch(checked = current.useTls, onCheckedChange = { form = current.copy(useTls = it) })
        }
        OutlinedTextField(
            value = current.topic,
            onValueChange = { form = current.copy(topic = it) },
            label = { Text("Topic") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = current.username,
            onValueChange = { form = current.copy(username = it) },
            label = { Text("Username (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = current.password,
            onValueChange = { form = current.copy(password = it) },
            label = { Text("Password (optional)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = current.jsonField,
            onValueChange = { form = current.copy(jsonField = it) },
            label = { Text("JSON field path (optional, e.g. battery.percent)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = current.unitLabel,
            onValueChange = { form = current.copy(unitLabel = it) },
            label = { Text("Unit shown on watch (e.g. %)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("Poll interval", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PollInterval.entries.forEach { interval ->
                FilterChip(
                    selected = current.intervalMinutes == interval.minutes,
                    onClick = { form = current.copy(intervalMinutes = interval.minutes) },
                    label = { Text("${interval.minutes}m") },
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Enabled", Modifier.weight(1f))
            Switch(checked = current.enabled, onCheckedChange = { form = current.copy(enabled = it) })
        }

        Button(
            onClick = {
                val toSave = current
                scope.launch {
                    repository.update(toSave)
                    if (toSave.enabled && toSave.isConfigured) {
                        AlarmScheduler.scheduleNext(context, 0)
                    } else {
                        AlarmScheduler.cancel(context)
                    }
                }
            },
            enabled = current.isConfigured,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }

        OutlinedButton(
            onClick = {
                val toTest = current
                scope.launch {
                    testing = true
                    testResult = null
                    testResult = try {
                        val value = withContext(Dispatchers.IO) { MqttFetcher.fetchOnce(toTest) }
                        try {
                            withContext(Dispatchers.IO) { WatchSync.push(context, toTest, value) }
                            "Got \"$value${toTest.unitLabel}\" and pushed it to the watch"
                        } catch (e: Exception) {
                            "Got \"$value${toTest.unitLabel}\" from MQTT, but pushing to the watch failed: ${e.message}"
                        }
                    } catch (e: Exception) {
                        "Failed: ${e.message}"
                    } finally {
                        testing = false
                    }
                }
            },
            enabled = current.isConfigured && !testing,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (testing) "Testing..." else "Test & push to watch now") }

        testResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}
