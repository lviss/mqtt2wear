package org.mqtt2wear.mobile.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "mqtt2wear_settings")

/** Persists [Mqtt2WearSettings] via DataStore; the only place either process touches it. */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val ENABLED = booleanPreferencesKey("enabled")
        val HOST = stringPreferencesKey("host")
        val PORT = intPreferencesKey("port")
        val USE_TLS = booleanPreferencesKey("use_tls")
        val TOPIC = stringPreferencesKey("topic")
        val USERNAME = stringPreferencesKey("username")
        val PASSWORD = stringPreferencesKey("password")
        val JSON_FIELD = stringPreferencesKey("json_field")
        val UNIT_LABEL = stringPreferencesKey("unit_label")
        val INTERVAL_MINUTES = intPreferencesKey("interval_minutes")
    }

    val settings: Flow<Mqtt2WearSettings> = context.dataStore.data.map { prefs ->
        val defaults = Mqtt2WearSettings()
        Mqtt2WearSettings(
            enabled = prefs[Keys.ENABLED] ?: defaults.enabled,
            host = prefs[Keys.HOST] ?: defaults.host,
            port = prefs[Keys.PORT] ?: defaults.port,
            useTls = prefs[Keys.USE_TLS] ?: defaults.useTls,
            topic = prefs[Keys.TOPIC] ?: defaults.topic,
            username = prefs[Keys.USERNAME] ?: defaults.username,
            password = prefs[Keys.PASSWORD] ?: defaults.password,
            jsonField = prefs[Keys.JSON_FIELD] ?: defaults.jsonField,
            unitLabel = prefs[Keys.UNIT_LABEL] ?: defaults.unitLabel,
            intervalMinutes = prefs[Keys.INTERVAL_MINUTES] ?: defaults.intervalMinutes,
        )
    }

    suspend fun current(): Mqtt2WearSettings = settings.first()

    suspend fun update(settings: Mqtt2WearSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ENABLED] = settings.enabled
            prefs[Keys.HOST] = settings.host
            prefs[Keys.PORT] = settings.port
            prefs[Keys.USE_TLS] = settings.useTls
            prefs[Keys.TOPIC] = settings.topic
            prefs[Keys.USERNAME] = settings.username
            prefs[Keys.PASSWORD] = settings.password
            prefs[Keys.JSON_FIELD] = settings.jsonField
            prefs[Keys.UNIT_LABEL] = settings.unitLabel
            prefs[Keys.INTERVAL_MINUTES] = settings.intervalMinutes
        }
    }
}
