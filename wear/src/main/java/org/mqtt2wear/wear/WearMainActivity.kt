package org.mqtt2wear.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.wear.compose.material.MaterialTheme
import org.mqtt2wear.wear.settings.SettingsStore
import org.mqtt2wear.wear.ui.SettingsScreen

class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SettingsStore(applicationContext)
        setContent {
            MaterialTheme {
                SettingsScreen(store)
            }
        }
    }
}
