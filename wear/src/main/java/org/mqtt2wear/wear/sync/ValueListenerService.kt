package org.mqtt2wear.wear.sync

import android.content.ComponentName
import android.util.Log
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mqtt2wear.common.Mqtt2WearContract
import org.mqtt2wear.common.PollInterval
import org.mqtt2wear.wear.complication.ValueComplicationService

private const val TAG = "Mqtt2WearSync"

/** Caches whatever the phone last pushed and nudges the complication to redraw from it. */
class ValueListenerService : WearableListenerService() {

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        Log.d(TAG, "onDataChanged: ${dataEvents.count} event(s)")

        // Extract everything synchronously before releasing the buffer -- its contents aren't
        // valid once released, so none of this can be deferred into the coroutine below.
        var latest: Triple<String, String, Int>? = null
        for (event in dataEvents) {
            Log.d(TAG, "event type=${event.type} path=${event.dataItem.uri.path}")
            if (event.type != DataEvent.TYPE_CHANGED) continue
            if (event.dataItem.uri.path != Mqtt2WearContract.VALUE_PATH) continue
            val map = DataMapItem.fromDataItem(event.dataItem).dataMap
            latest = Triple(
                map.getString(Mqtt2WearContract.KEY_VALUE, ""),
                map.getString(Mqtt2WearContract.KEY_UNIT, ""),
                map.getInt(Mqtt2WearContract.KEY_INTERVAL_MINUTES, PollInterval.DEFAULT.minutes),
            )
        }
        dataEvents.release()

        if (latest == null) {
            Log.d(TAG, "no event matched ${Mqtt2WearContract.VALUE_PATH}; ignoring")
            return
        }
        val (value, unit, intervalMinutes) = latest
        Log.d(TAG, "caching value=\"$value\" unit=\"$unit\" intervalMinutes=$intervalMinutes")
        CoroutineScope(Dispatchers.IO).launch {
            ValueStore(applicationContext).save(value, unit, intervalMinutes)
            Log.d(TAG, "saved to ValueStore, requesting complication update")
            ComplicationDataSourceUpdateRequester.create(
                context = applicationContext,
                complicationDataSourceComponent = ComponentName(applicationContext, ValueComplicationService::class.java),
            ).requestUpdateAll()
        }
    }
}
