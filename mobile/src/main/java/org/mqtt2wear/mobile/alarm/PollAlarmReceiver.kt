package org.mqtt2wear.mobile.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.mqtt2wear.common.PollInterval
import org.mqtt2wear.mobile.mqtt.MqttFetcher
import org.mqtt2wear.mobile.settings.SettingsRepository
import org.mqtt2wear.mobile.sync.WatchSync

private const val TAG = "Mqtt2WearPoll"

/**
 * One poll cycle: read settings, connect/fetch/disconnect, push to the watch on success,
 * schedule the next alarm. Runs inside `goAsync()`'s background window (a few seconds, well
 * under its ~10s budget) rather than a foreground service, since the whole cycle is short-lived
 * by design -- see [MqttFetcher].
 */
class PollAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                runPollCycle(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        suspend fun runPollCycle(context: Context) {
            val repo = SettingsRepository(context)
            val settings = repo.current()
            if (!settings.enabled || !settings.isConfigured) {
                AlarmScheduler.cancel(context)
                return
            }

            val wakeLock = acquireWakeLock(context)
            try {
                val value = try {
                    MqttFetcher.fetchOnce(settings)
                } catch (e: Exception) {
                    // Deliberately not surfaced to the watch: the watch keeps showing its last
                    // known good value, and we just try again next cycle.
                    Log.w(TAG, "Poll failed, keeping watch's last known value", e)
                    null
                }
                if (value != null) {
                    try {
                        WatchSync.push(context, settings, value)
                    } catch (e: Exception) {
                        Log.w(TAG, "Fetched a value but failed to push it to the watch", e)
                    }
                }
            } finally {
                wakeLock.release()
                AlarmScheduler.scheduleNext(context, PollInterval.fromMinutes(settings.intervalMinutes).millis)
            }
        }

        private fun acquireWakeLock(context: Context): PowerManager.WakeLock {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mqtt2wear:poll")
            wakeLock.acquire(20_000)
            return wakeLock
        }
    }
}
