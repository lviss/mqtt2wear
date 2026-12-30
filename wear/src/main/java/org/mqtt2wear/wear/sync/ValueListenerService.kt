package org.mqtt2wear.wear.sync

import android.content.ComponentName
import android.util.Log
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mqtt2wear.common.Mqtt2WearContract
import org.mqtt2wear.common.PollInterval
import org.mqtt2wear.wear.complication.ValueComplicationService

private const val TAG = "Mqtt2WearSync"

/**
 * Caches whatever the phone last pushed and nudges the complication to redraw from it. Listens
 * on two separate transports for the same logical update -- see [org.mqtt2wear.mobile.sync.WatchSync]
 * for why: [onDataChanged] (DataClient's eventually-consistent synced store) and
 * [onMessageReceived] (MessageClient's direct, right-now RPC to an already-connected node) --
 * either one landing is enough.
 */
class ValueListenerService : WearableListenerService() {

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        Log.d(TAG, "onDataChanged: ${dataEvents.count} event(s)")

        // Extract everything synchronously before releasing the buffer -- its contents aren't
        // valid once released, so none of this can't be deferred into a later coroutine.
        var latest: DataMap? = null
        for (event in dataEvents) {
            Log.d(TAG, "event type=${event.type} path=${event.dataItem.uri.path}")
            if (event.type != DataEvent.TYPE_CHANGED) continue
            if (event.dataItem.uri.path != Mqtt2WearContract.VALUE_PATH) continue
            latest = DataMapItem.fromDataItem(event.dataItem).dataMap
        }
        dataEvents.release()

        if (latest == null) {
            Log.d(TAG, "onDataChanged: no event matched ${Mqtt2WearContract.VALUE_PATH}; ignoring")
            return
        }
        handleIncomingDataMap(latest, source = "onDataChanged")
    }

    override fun onMessageReceived(event: MessageEvent) {
        Log.d(TAG, "onMessageReceived: path=${event.path}")
        if (event.path != Mqtt2WearContract.VALUE_PATH) {
            Log.d(TAG, "onMessageReceived: path didn't match; ignoring")
            return
        }
        handleIncomingDataMap(DataMap.fromByteArray(event.data), source = "onMessageReceived")
    }

    private fun handleIncomingDataMap(map: DataMap, source: String) {
        val value = map.getString(Mqtt2WearContract.KEY_VALUE, "")
        val unit = map.getString(Mqtt2WearContract.KEY_UNIT, "")
        val intervalMinutes = map.getInt(Mqtt2WearContract.KEY_INTERVAL_MINUTES, PollInterval.DEFAULT.minutes)
        Log.d(TAG, "$source: caching value=\"$value\" unit=\"$unit\" intervalMinutes=$intervalMinutes")
        CoroutineScope(Dispatchers.IO).launch {
            ValueStore(applicationContext).save(value, unit, intervalMinutes)
            Log.d(TAG, "$source: saved to ValueStore, requesting complication update")
            ComplicationDataSourceUpdateRequester.create(
                context = applicationContext,
                complicationDataSourceComponent = ComponentName(applicationContext, ValueComplicationService::class.java),
            ).requestUpdateAll()
        }
    }
}
