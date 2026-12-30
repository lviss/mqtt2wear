package org.mqtt2wear.mobile.settings

import org.mqtt2wear.common.PollInterval

/**
 * Everything the phone needs to poll one MQTT topic and relay it to the watch. [jsonField] empty
 * means the payload is treated as plain text (trimmed, used as-is); non-empty is a dot-separated
 * path into a JSON object payload (e.g. "battery.percent").
 */
data class Mqtt2WearSettings(
    val enabled: Boolean = false,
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
        get() = host.isNotBlank() && topic.isNotBlank() && port in 1..65535
}
