package org.mqtt2wear.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import org.mqtt2wear.wear.sync.CachedValue
import org.mqtt2wear.wear.sync.ValueStore

class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = ValueStore(applicationContext)
        setContent {
            MaterialTheme {
                WearStatusScreen(store)
            }
        }
    }
}

@Composable
private fun WearStatusScreen(store: ValueStore) {
    LaunchedEffect(Unit) { store.refreshFromDataLayerIfEmpty() }

    val cached by store.cached.collectAsState(initial = CachedValue())

    Box(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (cached.hasData) {
                Text("${cached.value}${cached.unit}", style = MaterialTheme.typography.display2)
                Text(
                    "Add the \"MQTT value\" complication to a watch face.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.caption2,
                )
            } else {
                Text(
                    "Not synced yet.\nConfigure mqtt2wear on your phone.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.body2,
                )
            }
        }
    }
}
