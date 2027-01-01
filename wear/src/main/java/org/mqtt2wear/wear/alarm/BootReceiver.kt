package org.mqtt2wear.wear.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mqtt2wear.wear.settings.SettingsStore

/** Exact alarms do not survive a reboot; this re-arms the poll cycle if it was left enabled. */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = SettingsStore(appContext).current()
                if (settings.enabled && settings.isConfigured) {
                    AlarmScheduler.scheduleNext(appContext, 0)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
