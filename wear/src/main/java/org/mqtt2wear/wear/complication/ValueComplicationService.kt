package org.mqtt2wear.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import org.mqtt2wear.wear.cache.ValueStore

/**
 * UPDATE_PERIOD_SECONDS is 0 in the manifest -- this never gets polled by the system on a timer.
 * It only ever (re)renders from [ValueStore]'s cache; [org.mqtt2wear.wear.alarm.PollAlarmReceiver]
 * is what asks the system to call this again, right after each poll cycle finishes.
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

        val cached = ValueStore(applicationContext).current()
        if (!cached.hasData) {
            return ShortTextComplicationData.Builder(
                text = PlainComplicationText.Builder("--").build(),
                contentDescription = PlainComplicationText.Builder(
                    "mqtt2wear: not yet synced -- configure it on the watch",
                ).build(),
            ).build()
        }

        val ageMs = System.currentTimeMillis() - cached.updatedAtMs
        val display = "${cached.value}${cached.unit}"

        val description = buildString {
            append(display)
            append(" from MQTT, updated ")
            append(formatAge(ageMs))
            append(" ago")
            if (cached.error.isNotBlank()) {
                append(" -- last poll failed: ")
                append(cached.error)
            }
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
