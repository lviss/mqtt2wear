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
 * SHORT_TEXT only -- see [PercentValueComplicationService] for the RANGED_VALUE (ring/
 * progress-bar) sibling, and [ComplicationRendering]'s doc comment for why these are two separate
 * services rather than one supporting both types.
 *
 * Extends the suspend-friendly wrapper (not ComplicationDataSourceService directly): the plain
 * base class's onComplicationRequest is callback-style, not a suspend fun.
 */
class TextValueComplicationService : SuspendingComplicationDataSourceService() {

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

        return ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(ComplicationRendering.display(cached)).build(),
            contentDescription = PlainComplicationText.Builder(
                ComplicationRendering.description(cached),
            ).build(),
        ).build()
    }
}
