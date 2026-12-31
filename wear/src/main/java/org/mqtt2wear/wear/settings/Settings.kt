package org.mqtt2wear.wear.settings

import org.mqtt2wear.wear.PollInterval

/**
 * Everything the watch needs to join the tailnet and poll one MQTT topic, entered entirely on
 * the watch itself -- there is no phone companion app to configure this from. [jsonField] empty
 * means the payload is treated as plain text (trimmed, used as-is); non-empty is a dot-separated
 * path into a JSON object payload (e.g. "battery.percent").
 */
data class Settings(
    val enabled: Boolean = false,
    val authKey: String = "",
    /** Empty uses Tailscale's own default coordination server; set for a self-hosted Headscale. */
    val controlUrl: String = "",
    val host: String = "",
    val port: Int = 1883,
    val useTls: Boolean = false,
    val topic: String = "",
    val username: String = "",
    val password: String = "",
    val jsonField: String = "",
    val unitLabel: String = "%",
    val intervalMinutes: Int = PollInterval.DEFAULT.minutes,
) {
    val isConfigured: Boolean
        get() = authKey.isNotBlank() && host.isNotBlank() && topic.isNotBlank() && port in 1..65535
}
