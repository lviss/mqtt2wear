package org.mqtt2wear.common

/**
 * Wire contract for the Wearable Data Layer sync between the mobile app and the watch.
 * Both modules depend on this module instead of duplicating these strings, so a path/key
 * typo on one side fails to compile rather than silently never syncing.
 */
object Mqtt2WearContract {
    const val VALUE_PATH = "/mqtt2wear/value"

    const val KEY_VALUE = "value"
    const val KEY_UNIT = "unit"
    const val KEY_UPDATED_AT_MS = "updated_at_ms"
    const val KEY_INTERVAL_MINUTES = "interval_minutes"
}

/**
 * The only poll cadences exposed in settings. Android's PeriodicWorkRequest has a hard 15-minute
 * floor, so every one of these (including the two below that floor) is driven by a
 * self-rescheduling exact alarm instead of WorkManager -- see the mobile module's AlarmScheduler.
 */
enum class PollInterval(val minutes: Int) {
    ONE(1),
    FIVE(5),
    TEN(10),
    THIRTY(30);

    val millis: Long get() = minutes * 60_000L

    companion object {
        val DEFAULT = FIVE

        fun fromMinutes(minutes: Int): PollInterval = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}
