package org.mqtt2wear.mobile.sync

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import org.mqtt2wear.common.Mqtt2WearContract
import org.mqtt2wear.mobile.settings.Mqtt2WearSettings
import java.util.concurrent.TimeUnit

private const val TAG = "Mqtt2WearSync"

/**
 * Pushes a fetched value to the watch via the Data Layer. Only called on a successful fetch --
 * see [org.mqtt2wear.mobile.alarm.PollAlarmReceiver] for why a failed poll is just retried next
 * cycle instead of overwriting the watch's last-known-good cached value.
 */
object WatchSync {

    fun push(context: Context, settings: Mqtt2WearSettings, value: String) {
        // Bluetooth-level notification mirroring (which can work fine) and Play Services' own
        // Wearable node connection (which this call actually depends on) are two separate
        // things -- logging connected nodes here directly answers "does Play Services even see
        // a paired watch right now," independent of anything else in this app.
        val nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes, 10, TimeUnit.SECONDS)
        Log.d(TAG, "connected nodes: ${nodes.map { "${it.displayName} (id=${it.id}, nearby=${it.isNearby})" }}")
        if (nodes.isEmpty()) {
            Log.w(TAG, "no connected Wear nodes -- Play Services does not see a paired watch right now")
        }

        val request = PutDataMapRequest.create(Mqtt2WearContract.VALUE_PATH).apply {
            dataMap.putString(Mqtt2WearContract.KEY_VALUE, value)
            dataMap.putString(Mqtt2WearContract.KEY_UNIT, settings.unitLabel)
            dataMap.putLong(Mqtt2WearContract.KEY_UPDATED_AT_MS, System.currentTimeMillis())
            dataMap.putInt(Mqtt2WearContract.KEY_INTERVAL_MINUTES, settings.intervalMinutes)
        }.asPutDataRequest().setUrgent()

        // Blocking: we're already off the main thread inside the alarm receiver's coroutine, and
        // a short, bounded wait here is simpler than threading a callback through goAsync().
        Tasks.await(Wearable.getDataClient(context).putDataItem(request), 10, TimeUnit.SECONDS)
        Log.d(TAG, "putDataItem succeeded for ${Mqtt2WearContract.VALUE_PATH}")
    }
}
