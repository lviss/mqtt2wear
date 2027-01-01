package org.mqtt2wear.wear.settings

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

/** Persists [Settings] via DataStore -- the only place on-watch settings are read or written. */
class SettingsStore(private val context: Context) {

    private object Keys {
        val ENABLED = booleanPreferencesKey("enabled")
        val AUTH_KEY = stringPreferencesKey("auth_key")
        val CONTROL_URL = stringPreferencesKey("control_url")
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

    val settings: Flow<Settings> = context.dataStore.data.map { prefs ->
        val defaults = Settings()
        Settings(
            enabled = prefs[Keys.ENABLED] ?: defaults.enabled,
            authKey = prefs[Keys.AUTH_KEY] ?: defaults.authKey,
            controlUrl = prefs[Keys.CONTROL_URL] ?: defaults.controlUrl,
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

    suspend fun current(): Settings = settings.first()

    suspend fun update(settings: Settings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ENABLED] = settings.enabled
            prefs[Keys.AUTH_KEY] = settings.authKey
            prefs[Keys.CONTROL_URL] = settings.controlUrl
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
