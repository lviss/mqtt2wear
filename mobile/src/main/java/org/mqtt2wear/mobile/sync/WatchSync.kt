package org.mqtt2wear.mobile.sync

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import org.mqtt2wear.common.Mqtt2WearContract
import org.mqtt2wear.mobile.settings.Mqtt2WearSettings
import java.util.concurrent.TimeUnit

/**
 * Pushes a fetched value to the watch via the Data Layer. Only called on a successful fetch --
 * see [org.mqtt2wear.mobile.alarm.PollAlarmReceiver] for why a failed poll is just retried next
 * cycle instead of overwriting the watch's last-known-good cached value.
 */
object WatchSync {

    fun push(context: Context, settings: Mqtt2WearSettings, value: String) {
        val request = PutDataMapRequest.create(Mqtt2WearContract.VALUE_PATH).apply {
            dataMap.putString(Mqtt2WearContract.KEY_VALUE, value)
            dataMap.putString(Mqtt2WearContract.KEY_UNIT, settings.unitLabel)
            dataMap.putLong(Mqtt2WearContract.KEY_UPDATED_AT_MS, System.currentTimeMillis())
            dataMap.putInt(Mqtt2WearContract.KEY_INTERVAL_MINUTES, settings.intervalMinutes)
        }.asPutDataRequest().setUrgent()

        // Blocking: we're already off the main thread inside the alarm receiver's coroutine, and
        // a short, bounded wait here is simpler than threading a callback through goAsync().
        Tasks.await(Wearable.getDataClient(context).putDataItem(request), 10, TimeUnit.SECONDS)
    }
}
