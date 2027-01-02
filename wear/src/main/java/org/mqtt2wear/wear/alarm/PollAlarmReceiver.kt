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
        // Everything below the settings read used to run outside any try/finally that reaches
        // AlarmScheduler, so an exception there (from SettingsStore.current() itself, or from
        // acquireWakeLock) would propagate out of runPollCycle uncaught -- the calling
        // scope.launch's bare SupervisorJob isolates that failure but never reschedules, which
        // permanently ends the self-rescheduling chain after whichever link threw. The whole
        // decision now lives in one outer try/finally so a reschedule (or cancel, if we managed
        // to confirm the user turned it off) always happens, no matter what fails above it.
        // Defaults to rescheduling at the fallback interval rather than cancelling on a settings-
        // read failure specifically so a transient error doesn't strand the user the same way a
        // confirmed "disabled" reading should -- only a successful read of enabled=false or an
        // incomplete configuration earns an actual cancel().
        suspend fun runPollCycle(context: Context) {
            val settingsStore = SettingsStore(context)
            var shouldReschedule = true
            var delayMillis = PollInterval.DEFAULT.millis
            try {
                Log.i(TAG, "Poll cycle starting")
                val settings = settingsStore.current()
                delayMillis = PollInterval.fromMinutes(settings.intervalMinutes).millis
                if (!settings.enabled || !settings.isConfigured) {
                    shouldReschedule = false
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
                }
            } finally {
                try {
                    if (shouldReschedule) {
                        AlarmScheduler.scheduleNext(context, delayMillis)
                        Log.i(TAG, "Poll cycle finished, rescheduled in ${delayMillis}ms")
                    } else {
                        AlarmScheduler.cancel(context)
                        Log.i(TAG, "Poll cycle finished, alarm cancelled (disabled or unconfigured)")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to resync alarm state after poll cycle", e)
                }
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
