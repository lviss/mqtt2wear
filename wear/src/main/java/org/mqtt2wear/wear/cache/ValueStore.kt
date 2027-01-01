package org.mqtt2wear.wear.cache

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "mqtt2wear_cache")

data class CachedValue(
    val value: String = "",
    val unit: String = "",
    val updatedAtMs: Long = 0L,
    val error: String = "",
) {
    val hasData: Boolean get() = updatedAtMs > 0L
}

/**
 * The watch's last-known-good fetch result. Written only by [org.mqtt2wear.wear.alarm.PollAlarmReceiver]
 * after it calls into the embedded tsnet+MQTT client directly -- there is no phone and no push
 * path anymore, so this is strictly local state the watch produces for itself.
 */
class ValueStore(private val context: Context) {

    private object Keys {
        val VALUE = stringPreferencesKey("value")
        val UNIT = stringPreferencesKey("unit")
        val UPDATED_AT_MS = longPreferencesKey("updated_at_ms")
        val ERROR = stringPreferencesKey("error")
    }

    val cached: Flow<CachedValue> = context.dataStore.data.map { prefs ->
        CachedValue(
            value = prefs[Keys.VALUE] ?: "",
            unit = prefs[Keys.UNIT] ?: "",
            updatedAtMs = prefs[Keys.UPDATED_AT_MS] ?: 0L,
            error = prefs[Keys.ERROR] ?: "",
        )
    }

    suspend fun current(): CachedValue = cached.first()

    suspend fun saveSuccess(value: String, unit: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.VALUE] = value
            prefs[Keys.UNIT] = unit
            prefs[Keys.UPDATED_AT_MS] = System.currentTimeMillis()
            prefs[Keys.ERROR] = ""
        }
    }

    /** A failed poll keeps the last-known-good value/unit, but records the error for display. */
    suspend fun saveError(message: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ERROR] = message
        }
    }
}
