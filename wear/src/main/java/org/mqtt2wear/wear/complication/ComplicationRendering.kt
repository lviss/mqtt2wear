package org.mqtt2wear.wear.complication

import org.mqtt2wear.wear.cache.CachedValue

/**
 * Shared rendering helpers for this app's two separate complication data sources --
 * [TextValueComplicationService] (SHORT_TEXT) and [PercentValueComplicationService]
 * (RANGED_VALUE). They are two distinct services, not one service supporting both types, so each
 * shows up under its own name in a watch face's complication picker and the user can tell them
 * apart and pick whichever rendering actually makes sense for their data (free text vs. a 0-100
 * value) -- a single data source offering both types would otherwise show up identically-named in
 * both a text slot's and a ring slot's provider list.
 */
internal object ComplicationRendering {
    fun display(cached: CachedValue): String = "${cached.value}${cached.unit}"

    fun description(cached: CachedValue): String {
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
