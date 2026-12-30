package org.mqtt2wear.mobile.mqtt

import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import org.mqtt2wear.mobile.settings.Mqtt2WearSettings
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

/**
 * Connects, subscribes, waits for exactly one message (the broker's retained value, expected to
 * arrive immediately on subscribe) and disconnects -- never a long-lived connection. This is what
 * lets the whole poll cycle fit inside [org.mqtt2wear.mobile.alarm.PollAlarmReceiver]'s short
 * `goAsync()` window instead of needing a foreground service.
 */
object MqttFetcher {

    class NoRetainedMessageException(topic: String) :
        Exception("No message received on \"$topic\" within the timeout -- is it retained?")

    fun fetchOnce(settings: Mqtt2WearSettings, timeoutMs: Long = 10_000): String {
        val scheme = if (settings.useTls) "ssl" else "tcp"
        val brokerUri = "$scheme://${settings.host}:${settings.port}"
        val clientId = "mqtt2wear-" + UUID.randomUUID().toString().take(8)

        val client = MqttClient(brokerUri, clientId, MemoryPersistence())
        val latch = CountDownLatch(1)
        var payload: ByteArray? = null

        client.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) = Unit

            override fun messageArrived(topic: String?, message: MqttMessage) {
                payload = message.payload
                latch.countDown()
            }

            override fun deliveryComplete(token: org.eclipse.paho.client.mqttv3.IMqttDeliveryToken?) = Unit
        })

        try {
            val options = MqttConnectOptions().apply {
                isCleanSession = true
                connectionTimeout = 8
                keepAliveInterval = 15
                if (settings.username.isNotBlank()) {
                    userName = settings.username
                    password = settings.password.toCharArray()
                }
                if (settings.useTls) {
                    socketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                }
            }
            client.connect(options)
            client.subscribe(settings.topic, 1)

            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw NoRetainedMessageException(settings.topic)
            }
        } finally {
            runCatching { client.disconnectForcibly(1_000) }
            runCatching { client.close() }
        }

        val text = String(payload ?: ByteArray(0), Charsets.UTF_8).trim()
        return if (settings.jsonField.isBlank()) text else extractJsonField(text, settings.jsonField)
    }

    /** Resolves a dot-separated path (e.g. "battery.percent") into a flat or nested JSON object. */
    private fun extractJsonField(json: String, path: String): String {
        var current: Any = JSONObject(json)
        for (segment in path.split(".")) {
            current = (current as JSONObject).get(segment)
        }
        return current.toString()
    }
}
