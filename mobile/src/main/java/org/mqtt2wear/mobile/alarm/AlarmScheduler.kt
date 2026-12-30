package org.mqtt2wear.mobile.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Drives the poll cycle via exact alarms rather than WorkManager: PeriodicWorkRequest has a hard
 * 15-minute floor, which can't express the 1/5/10-minute options this app offers. Each fired
 * alarm is one-shot and [PollAlarmReceiver] schedules the next one itself after the cycle
 * finishes, rather than a single repeating alarm -- that keeps the cadence tied to when the last
 * poll actually completed, not a fixed wall-clock grid it could drift from under Doze.
 */
object AlarmScheduler {
    private const val REQUEST_CODE = 1001
    private const val ACTION = "org.mqtt2wear.mobile.action.POLL"

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, PollAlarmReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** API 31+ requires this permission to be user-granted before an exact alarm can fire on time. */
    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun scheduleNext(context: Context, delayMillis: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val triggerAt = System.currentTimeMillis() + delayMillis
        val pi = pendingIntent(context)
        if (canScheduleExactAlarms(context)) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } else {
            // Degrades to inexact timing rather than never firing; the settings screen also
            // surfaces a one-tap action to grant the exact-alarm permission for accurate timing.
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context))
    }
}
