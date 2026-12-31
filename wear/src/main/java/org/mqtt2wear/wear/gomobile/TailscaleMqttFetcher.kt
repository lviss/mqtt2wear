package org.mqtt2wear.wear.gomobile

import android.content.Context
import mqtt2wear.Mqtt2wear
import org.mqtt2wear.wear.settings.Settings

/**
 * Thin wrapper around the embedded Go binding (see `/gomobile` at the repo root): joins the
 * tailnet via tsnet (userspace, no VpnService -- Wear OS doesn't support VpnService at all) and
 * reads one retained MQTT value, entirely off-device-network, with no phone involved. The whole
 * connect/subscribe/wait/disconnect cycle happens inside that one Go call; gomobile can't expose
 * a raw socket across the Kotlin boundary for a Kotlin-side MQTT client to drive.
 */
object TailscaleMqttFetcher {

    /** Fixed tailnet node name for this watch -- shows up in the Tailscale admin console. */
    private const val TSNET_HOSTNAME = "mqtt2wear-watch"

    fun fetchOnce(context: Context, settings: Settings, timeoutSeconds: Int = 20): String {
        val stateDir = context.filesDir.resolve("tsnet").apply { mkdirs() }.absolutePath
        // Must happen before fetchValue -- see AndroidInterfaceProvider's doc comment for why
        // tsnet can't enumerate interfaces itself on Android without this.
        Mqtt2wear.registerInterfaceProvider(AndroidInterfaceProvider)
        return Mqtt2wear.fetchValue(
            stateDir,
            settings.authKey,
            settings.controlUrl,
            TSNET_HOSTNAME,
            settings.host,
            settings.port.toLong(),
            settings.useTls,
            settings.topic,
            settings.username,
            settings.password,
            settings.jsonField,
            timeoutSeconds.toLong(),
        )
    }
}
