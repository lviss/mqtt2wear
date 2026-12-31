package org.mqtt2wear.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import org.mqtt2wear.wear.cache.CachedValue
import org.mqtt2wear.wear.cache.ValueStore

/**
 * RANGED_VALUE's progress-ring display assumes a plain 0-100 percentage-shaped value -- this
 * app's original and still primary use case -- rather than trying to infer bounds for whatever
 * arbitrary custom MQTT value a user points it at.
 */
private const val RANGED_MIN = 0f
private const val RANGED_MAX = 100f

/**
 * UPDATE_PERIOD_SECONDS is 0 in the manifest -- this never gets polled by the system on a timer.
 * It only ever (re)renders from [ValueStore]'s cache; [org.mqtt2wear.wear.alarm.PollAlarmReceiver]
 * is what asks the system to call this again, right after each poll cycle finishes.
 *
 * Extends the suspend-friendly wrapper (not ComplicationDataSourceService directly): the plain
 * base class's onComplicationRequest is callback-style, not a suspend fun.
 */
class ValueComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = when (type) {
        ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder("72%").build(),
            contentDescription = PlainComplicationText.Builder("mqtt2wear preview value").build(),
        ).build()

        ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
            value = 72f,
            min = RANGED_MIN,
            max = RANGED_MAX,
            contentDescription = PlainComplicationText.Builder("mqtt2wear preview value").build(),
        ).setText(PlainComplicationText.Builder("72%").build()).build()

        else -> null
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val cached = ValueStore(applicationContext).current()
        return when (request.complicationType) {
            ComplicationType.SHORT_TEXT -> shortText(cached)
            ComplicationType.RANGED_VALUE -> rangedValue(cached)
            else -> null
        }
    }

    private fun shortText(cached: CachedValue): ComplicationData {
        if (!cached.hasData) {
            return ShortTextComplicationData.Builder(
                text = PlainComplicationText.Builder("--").build(),
                contentDescription = PlainComplicationText.Builder(
                    "mqtt2wear: not yet synced -- configure it on the watch",
                ).build(),
            ).build()
        }

        return ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(display(cached)).build(),
            contentDescription = PlainComplicationText.Builder(description(cached)).build(),
        ).build()
    }

    /**
     * Only offered when the cached value actually parses as a number: a non-numeric custom MQTT
     * value (free text -- this app is intentionally generic beyond its original Tesla-battery-%
     * use case) has no sensible position on a 0-100 ring, so this returns null rather than
     * fabricating one. A null result here (including while nothing has synced yet) just leaves
     * the watch face showing whatever it last had for that complication slot.
     */
    private fun rangedValue(cached: CachedValue): ComplicationData? {
        if (!cached.hasData) return null
        val numericValue = cached.value.toFloatOrNull() ?: return null
        val clamped = numericValue.coerceIn(RANGED_MIN, RANGED_MAX)

        return RangedValueComplicationData.Builder(
            value = clamped,
            min = RANGED_MIN,
            max = RANGED_MAX,
            contentDescription = PlainComplicationText.Builder(description(cached)).build(),
        ).setText(PlainComplicationText.Builder(display(cached)).build()).build()
    }

    private fun display(cached: CachedValue): String = "${cached.value}${cached.unit}"

    private fun description(cached: CachedValue): String {
        val ageMs = System.currentTimeMillis() - cached.updatedAtMs
        return buildString {
            append(display(cached))
            append(" from MQTT, updated ")
            append(formatAge(ageMs))
            append(" ago")
            if (cached.error.isNotBlank()) {
                append(" -- last poll failed: ")
                append(cached.error)
            }
        }
    }

    private fun formatAge(ageMs: Long): String {
        val minutes = ageMs / 60_000
        return if (minutes < 1) "<1 min" else "$minutes min"
    }
}
