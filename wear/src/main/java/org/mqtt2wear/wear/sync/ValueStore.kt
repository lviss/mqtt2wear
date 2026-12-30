package org.mqtt2wear.wear.sync

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.mqtt2wear.common.Mqtt2WearContract
import org.mqtt2wear.common.PollInterval
import java.util.concurrent.TimeUnit

private val Context.dataStore by preferencesDataStore(name = "mqtt2wear_cache")
private const val TAG = "Mqtt2WearSync"

data class CachedValue(
    val value: String = "",
    val unit: String = "",
    val updatedAtMs: Long = 0L,
    val intervalMinutes: Int = PollInterval.DEFAULT.minutes,
) {
    val hasData: Boolean get() = updatedAtMs > 0L
}

/** The watch's own last-known-good cache, written only by [ValueListenerService]. */
class ValueStore(private val context: Context) {

    private object Keys {
        val VALUE = stringPreferencesKey("value")
        val UNIT = stringPreferencesKey("unit")
        val UPDATED_AT_MS = longPreferencesKey("updated_at_ms")
        val INTERVAL_MINUTES = intPreferencesKey("interval_minutes")
    }

    val cached: Flow<CachedValue> = context.dataStore.data.map { prefs ->
        CachedValue(
            value = prefs[Keys.VALUE] ?: "",
            unit = prefs[Keys.UNIT] ?: "",
            updatedAtMs = prefs[Keys.UPDATED_AT_MS] ?: 0L,
            intervalMinutes = prefs[Keys.INTERVAL_MINUTES] ?: PollInterval.DEFAULT.minutes,
        )
    }

    suspend fun current(): CachedValue = cached.first()

    suspend fun save(value: String, unit: String, intervalMinutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.VALUE] = value
            prefs[Keys.UNIT] = unit
            prefs[Keys.UPDATED_AT_MS] = System.currentTimeMillis()
            prefs[Keys.INTERVAL_MINUTES] = intervalMinutes
        }
    }

    /**
     * Directly queries the Data Layer for the current value instead of waiting for a future
     * change event -- a cache that's still empty might just never have been listening at the
     * right moment (e.g. installed after the phone's last push), not necessarily evidence that
     * nothing ever arrived. Only queries if the cache is actually empty, and is a no-op (not an
     * error) if the Data Layer has nothing either -- that's still a legitimate "nothing has been
     * pushed yet" state.
     *
     * `Tasks.await` blocks the calling thread and asserts it is never the main thread -- a real
     * call site crashed here with `IllegalStateException: Must not be called on the main
     * application thread`, because `WearMainActivity`'s `LaunchedEffect(Unit)` runs this suspend
     * fun on Compose's main dispatcher. `withContext(Dispatchers.IO)` makes this safe to call
     * from any suspend context, not just ones already off the main thread.
     */
    suspend fun refreshFromDataLayerIfEmpty() {
        if (current().hasData) return

        val uri = Uri.Builder().scheme("wear").path(Mqtt2WearContract.VALUE_PATH).build()
        val items = try {
            withContext(Dispatchers.IO) {
                Tasks.await(Wearable.getDataClient(context).getDataItems(uri), 10, TimeUnit.SECONDS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "refreshFromDataLayerIfEmpty: query failed", e)
            return
        }
        try {
            if (items.count == 0) {
                Log.d(TAG, "refreshFromDataLayerIfEmpty: Data Layer has nothing at $uri either")
                return
            }
            val map = DataMapItem.fromDataItem(items[0]).dataMap
            save(
                map.getString(Mqtt2WearContract.KEY_VALUE, ""),
                map.getString(Mqtt2WearContract.KEY_UNIT, ""),
                map.getInt(Mqtt2WearContract.KEY_INTERVAL_MINUTES, PollInterval.DEFAULT.minutes),
            )
            Log.d(TAG, "refreshFromDataLayerIfEmpty: caught up from existing Data Layer item")
        } finally {
            items.release()
        }
    }
}
