package org.mqtt2wear.wear.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mqtt2wear.wear.alarm.AlarmScheduler

/**
 * adb-driven configuration -- see AGENTS.md for why this exists alongside the on-watch
 * RemoteInput UI: a real device test found the tiny on-watch keyboard not reliably finishing and
 * returning a result when driven via `adb shell input text` for setup/testing, which makes long
 * fiddly values (an auth key, a Headscale URL) painful to get in any other way. Only fields
 * actually present in the intent's extras are changed; everything else is left as-is, so this can
 * be used for one field at a time or all of them at once.
 *
 * adb shell am broadcast -a org.mqtt2wear.wear.action.SET_SETTINGS -p org.mqtt2wear.wear \
 *   --es authKey "hskey-auth-..." --es controlUrl "https://headscale.example.com" \
 *   --es host "mqtt.example.com" --ei port 1883 --es topic "tesla/battery" \
 *   --ez enabled true --ei intervalMinutes 5
 *
 * Exported (so adb's `am broadcast` can reach it) with no permission guard -- on a personal,
 * single-user device this is an acceptable tradeoff for reliable setup; it does mean any other
 * app installed on the same watch could also send this broadcast and change these settings
 * (including the Tailscale auth key). Revisit if this watch is ever not solely yours.
 */
class SetSettingsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val extras = intent.extras ?: return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = SettingsStore(appContext)
                val current = store.current()
                val updated = current.copy(
                    enabled = if (extras.containsKey("enabled")) intent.getBooleanExtra("enabled", current.enabled) else current.enabled,
                    authKey = if (extras.containsKey("authKey")) intent.getStringExtra("authKey") ?: current.authKey else current.authKey,
                    controlUrl = if (extras.containsKey("controlUrl")) intent.getStringExtra("controlUrl") ?: current.controlUrl else current.controlUrl,
                    host = if (extras.containsKey("host")) intent.getStringExtra("host") ?: current.host else current.host,
                    port = if (extras.containsKey("port")) intent.getIntExtra("port", current.port) else current.port,
                    useTls = if (extras.containsKey("useTls")) intent.getBooleanExtra("useTls", current.useTls) else current.useTls,
                    topic = if (extras.containsKey("topic")) intent.getStringExtra("topic") ?: current.topic else current.topic,
                    username = if (extras.containsKey("username")) intent.getStringExtra("username") ?: current.username else current.username,
                    password = if (extras.containsKey("password")) intent.getStringExtra("password") ?: current.password else current.password,
                    jsonField = if (extras.containsKey("jsonField")) intent.getStringExtra("jsonField") ?: current.jsonField else current.jsonField,
                    unitLabel = if (extras.containsKey("unitLabel")) intent.getStringExtra("unitLabel") ?: current.unitLabel else current.unitLabel,
                    intervalMinutes = if (extras.containsKey("intervalMinutes")) {
                        intent.getIntExtra("intervalMinutes", current.intervalMinutes)
                    } else {
                        current.intervalMinutes
                    },
                )
                store.update(updated)
                if (updated.enabled && updated.isConfigured) {
                    AlarmScheduler.scheduleNext(appContext, 0)
                } else {
                    AlarmScheduler.cancel(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
