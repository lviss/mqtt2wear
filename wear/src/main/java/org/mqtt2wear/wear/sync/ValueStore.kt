package org.mqtt2wear.wear.sync

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.mqtt2wear.common.PollInterval

private val Context.dataStore by preferencesDataStore(name = "mqtt2wear_cache")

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
}
