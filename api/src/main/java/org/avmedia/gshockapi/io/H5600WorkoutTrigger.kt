package org.avmedia.gshockapi.io

/**
 * When a LifeLog read is followed by a workout download. The watch flags waiting workouts in `0x28` (step 8 of the setup;
 * seen on a GBX-H5600: index 6 is 1 after a workout until it is read), and a read also looks without the flag, rarely:
 * every [CHECK_EVERY_MS], or every [OPEN_EVERY_MS] while the app is open. The download skips workouts already fetched,
 * but a look is a whole session on the transfer channels at the short interval (about 30 frames, 15 s). It looked
 * once an hour until 0.1.525: 196 looks in 18 days found nothing, and every workout of the earlier logs was flagged,
 * at the setup of a link and at the reads before and after it. Pure.
 */
object WorkoutReadTrigger {
    /** Between two looks without the flag: three a day. */
    const val CHECK_EVERY_MS = 8 * 3_600_000L

    /** Between two looks without the flag while the app is open (a person looks for the workout now). */
    const val OPEN_EVERY_MS = 3_600_000L

    /** Index 6 counts after the code byte, so it is frame position 7 (`28 06 17 00 00 FA 00 01 04 00` = 1). */
    const val FLAG_POSITION = 7

    /** `0x28` index 6 of a raw answer (code byte first); null when the answer is missing or short. */
    fun flagOf(condition: ByteArray?): Int? = condition?.getOrNull(FLAG_POSITION)?.toInt()?.and(0xFF)

    /** The watch holds workouts the app has not fetched. */
    fun waiting(flag: Int?): Boolean = flag == 1 || flag == 2

    /**
     * [flag] = `0x28` index 6 (null when unknown), [lastCheckMs] = end of the last finished download (null = none yet).
     * [hourly] false: only flagged workouts are read, the look without the flag waits (the app holds it back).
     * [everyMs]: the time between two such looks ([CHECK_EVERY_MS], or [OPEN_EVERY_MS] while the app is open).
     */
    /** Opening the app or its Workouts page looks at once when the last look ended this long ago. */
    const val OPENED_EVERY_MS = 10 * 60_000L

    fun shouldDownload(flag: Int?, lastCheckMs: Long?, nowMs: Long, hourly: Boolean = true, everyMs: Long = CHECK_EVERY_MS): Boolean =
        waiting(flag) || (hourly && hourlyDue(lastCheckMs, nowMs, everyMs))

    /** The look without a flag is due. */
    fun hourlyDue(lastCheckMs: Long?, nowMs: Long, everyMs: Long = CHECK_EVERY_MS): Boolean =
        lastCheckMs == null || nowMs < lastCheckMs || nowMs - lastCheckMs >= everyMs
}
