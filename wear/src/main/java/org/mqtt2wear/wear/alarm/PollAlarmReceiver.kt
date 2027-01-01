package org.mqtt2wear.wear.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import android.content.ComponentName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.mqtt2wear.wear.PollInterval
import org.mqtt2wear.wear.cache.ValueStore
import org.mqtt2wear.wear.complication.PercentValueComplicationService
import org.mqtt2wear.wear.complication.TextValueComplicationService
import org.mqtt2wear.wear.gomobile.TailscaleMqttFetcher
import org.mqtt2wear.wear.settings.SettingsStore

private const val TAG = "Mqtt2WearPoll"

/**
 * One poll cycle, entirely on-watch now: read settings, join the tailnet, fetch the MQTT value,
 * leave the tailnet, cache the result, nudge the complication, schedule the next alarm. Runs
 * inside `goAsync()`'s background window rather than a foreground service, matching the no-extra-
 * notification stance this project already took on the (now-removed) phone side -- see AGENTS.md
 * for the real tradeoff that implies here: a slow tailnet connect (worst case, a first-ever
 * connect from a fresh install) could in principle run past what `goAsync()` safely covers and
 * get killed mid-fetch, in which case this cycle just fails and retries next interval, same as
 * any other poll failure.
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
            val settingsStore = SettingsStore(context)
            val settings = settingsStore.current()
            if (!settings.enabled || !settings.isConfigured) {
                AlarmScheduler.cancel(context)
                return
            }

            val wakeLock = acquireWakeLock(context)
            try {
                val valueStore = ValueStore(context)
                try {
                    val value = TailscaleMqttFetcher.fetchOnce(context, settings)
                    valueStore.saveSuccess(value, settings.unitLabel)
                } catch (e: Exception) {
                    // Deliberately keeps the last known good value: a failed poll is just
                    // retried next cycle, same policy the phone-relay design used.
                    Log.w(TAG, "Poll failed, keeping last known value", e)
                    valueStore.saveError(e.message ?: e.toString())
                }
                // Both data sources read from the same ValueStore, so nudge both regardless of
                // which one (if either) is actually assigned to a watch face slot right now --
                // requestUpdateAll on a data source nobody has assigned is a harmless no-op.
                for (service in listOf(TextValueComplicationService::class.java, PercentValueComplicationService::class.java)) {
                    ComplicationDataSourceUpdateRequester.create(
                        context = context,
                        complicationDataSourceComponent = ComponentName(context, service),
                    ).requestUpdateAll()
                }
            } finally {
                wakeLock.release()
                AlarmScheduler.scheduleNext(context, PollInterval.fromMinutes(settings.intervalMinutes).millis)
            }
        }

        private fun acquireWakeLock(context: Context): PowerManager.WakeLock {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mqtt2wear:poll")
            wakeLock.acquire(30_000)
            return wakeLock
        }
    }
}
