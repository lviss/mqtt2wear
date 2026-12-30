package org.mqtt2wear.wear

/**
 * The only poll cadences exposed in settings. Android's PeriodicWorkRequest has a hard 15-minute
 * floor, so every one of these (including the two below that floor) is driven by a
 * self-rescheduling exact alarm instead of WorkManager -- see AlarmScheduler.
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
