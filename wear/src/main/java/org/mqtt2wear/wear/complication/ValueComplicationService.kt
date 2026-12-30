package org.mqtt2wear.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import org.mqtt2wear.common.PollInterval
import org.mqtt2wear.wear.sync.ValueStore

/**
 * UPDATE_PERIOD_SECONDS is 0 in the manifest -- this never gets polled by the system on a timer.
 * It only ever (re)renders from [ValueStore]'s cache, and [org.mqtt2wear.wear.sync.ValueListenerService]
 * is what asks the system to call this again, right after a new value lands.
 *
 * Extends the suspend-friendly wrapper (not ComplicationDataSourceService directly): the plain
 * base class's onComplicationRequest is callback-style, not a suspend fun.
 */
class ValueComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) return null
        return ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder("72%").build(),
            contentDescription = PlainComplicationText.Builder("mqtt2wear preview value").build(),
        ).build()
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType != ComplicationType.SHORT_TEXT) return null

        val store = ValueStore(applicationContext)
        store.refreshFromDataLayerIfEmpty()
        val cached = store.current()
        if (!cached.hasData) {
            return ShortTextComplicationData.Builder(
                text = PlainComplicationText.Builder("--").build(),
                contentDescription = PlainComplicationText.Builder(
                    "mqtt2wear: not yet synced -- configure the phone app",
                ).build(),
            ).build()
        }

        val ageMs = System.currentTimeMillis() - cached.updatedAtMs
        val intervalMs = PollInterval.fromMinutes(cached.intervalMinutes).millis
        val isStale = ageMs > intervalMs * 3
        val display = "${cached.value}${cached.unit}"

        val description = buildString {
            append(display)
            append(" from MQTT, updated ")
            append(formatAge(ageMs))
            append(" ago")
            if (isStale) append(" -- phone may be unreachable")
        }

        return ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(display).build(),
            contentDescription = PlainComplicationText.Builder(description).build(),
        ).build()
    }

    private fun formatAge(ageMs: Long): String {
        val minutes = ageMs / 60_000
        return if (minutes < 1) "<1 min" else "$minutes min"
    }
}
