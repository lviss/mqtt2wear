package org.mqtt2wear.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import org.mqtt2wear.wear.cache.ValueStore

/**
 * This app's original and still primary use case is a percentage, so the ring hardcodes a plain
 * 0-100 range rather than trying to infer bounds for an arbitrary custom MQTT value.
 */
private const val RANGED_MIN = 0f
private const val RANGED_MAX = 100f

/**
 * UPDATE_PERIOD_SECONDS is 0 in the manifest -- see [TextValueComplicationService]'s doc comment
 * for why, and for why this is a separate service rather than one service supporting both types.
 *
 * RANGED_VALUE only (the system's ring/progress-bar complication style). Returns null -- rather
 * than fabricating a 0% that would look like real data -- whenever the cached value doesn't parse
 * as a Float (a free-text custom value has no sensible position on a 0-100 ring) or nothing has
 * synced yet; the watch face just keeps showing whatever it last had for that slot.
 */
class PercentValueComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.RANGED_VALUE) return null
        return RangedValueComplicationData.Builder(
            value = 72f,
            min = RANGED_MIN,
            max = RANGED_MAX,
            contentDescription = PlainComplicationText.Builder("mqtt2wear preview value").build(),
        ).setText(PlainComplicationText.Builder("72%").build()).build()
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType != ComplicationType.RANGED_VALUE) return null

        val cached = ValueStore(applicationContext).current()
        if (!cached.hasData) return null
        val numericValue = cached.value.toFloatOrNull() ?: return null
        val clamped = numericValue.coerceIn(RANGED_MIN, RANGED_MAX)

        return RangedValueComplicationData.Builder(
            value = clamped,
            min = RANGED_MIN,
            max = RANGED_MAX,
            contentDescription = PlainComplicationText.Builder(
                ComplicationRendering.description(cached),
            ).build(),
        ).setText(PlainComplicationText.Builder(ComplicationRendering.display(cached)).build()).build()
    }
}
