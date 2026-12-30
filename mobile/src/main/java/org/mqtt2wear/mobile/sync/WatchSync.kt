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
 * Pushes a fetched value to the watch over two separate transports. Only called on a successful
 * fetch -- see [org.mqtt2wear.mobile.alarm.PollAlarmReceiver] for why a failed poll is just
 * retried next cycle instead of overwriting the watch's last-known-good cached value.
 *
 * **Why two transports**: `DataClient.putDataItem` commits to a locally-durable, eventually-
 * synced store -- Play Services is supposed to propagate it to paired nodes in the background,
 * on its own schedule. A real debugging session found this silently never completing on a
 * GrapheneOS phone: the write committed locally (this call returned successfully, and
 * `connectedNodes` showed the watch as connected/nearby throughout), but the watch's own
 * `DataClient.getDataItems()` query for the same path kept coming back empty, for however long
 * was tested. GrapheneOS runs Play Services sandboxed/unprivileged rather than as the privileged
 * system component it is on stock Android, which plausibly starves exactly the kind of
 * background daemon that eventual-consistency sync depends on -- not confirmed as *the*
 * definitive cause, but consistent with every symptom observed. `MessageClient.sendMessage` is a
 * direct, right-now RPC to an already-connected node instead, with no background daemon in the
 * loop -- it either reaches the node over the live connection or fails immediately. Sending both
 * means either landing is enough; `DataClient` is kept because its eventual-consistency query is
 * still useful if the watch is briefly unreachable at push time and reconnects later.
 * `putDataItem`'s success/failure remains this function's own success signal (callers already
 * depend on that); a `sendMessage` failure is logged per node but does not fail this call, since
 * `putDataItem` succeeding is still a real success worth keeping.
 */
object WatchSync {

    fun push(context: Context, settings: Mqtt2WearSettings, value: String) {
        // Bluetooth-level notification mirroring (which can work fine) and Play Services' own
        // Wearable node connection (which both calls below actually depend on) are two separate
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

        for (node in nodes) {
            try {
                Tasks.await(
                    Wearable.getMessageClient(context)
                        .sendMessage(node.id, Mqtt2WearContract.VALUE_PATH, request.data),
                    10,
                    TimeUnit.SECONDS,
                )
                Log.d(TAG, "sendMessage succeeded to ${node.displayName}")
            } catch (e: Exception) {
                Log.w(TAG, "sendMessage failed to ${node.displayName}", e)
            }
        }

        // Blocking: we're already off the main thread inside the alarm receiver's coroutine, and
        // a short, bounded wait here is simpler than threading a callback through goAsync().
        Tasks.await(Wearable.getDataClient(context).putDataItem(request), 10, TimeUnit.SECONDS)
        Log.d(TAG, "putDataItem succeeded for ${Mqtt2WearContract.VALUE_PATH}")
    }
}
