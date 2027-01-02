package org.avmedia.gshockapi.io

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.avmedia.gshockapi.model.CardioStatus

/**
 * The tagged groups of the current values section 0x65: each group is one tag byte and a fixed-size content.
 * Pure. On a recorded transfer the body starts with group 0x5B, and the heart rate group 0x5E lands at body
 * offset 87, where [H5600HealthDecoder] reads the day's heart rate: the sizes below reproduce that layout.
 */
object H5600CurrentValues {
    const val TAG_CARDIO = 0x5B
    const val TAG_STEP_REMINDERS = 0x61
    private const val STEP_REMINDER_SLOTS = 24

    /** Content bytes after the tag. 0x61 is 24 times 2 BCD bytes (minute, hour) plus one padding byte. */
    private val GROUP_BYTES = mapOf(0x5D to 4, 0x5C to 10, TAG_CARDIO to 9, 0x60 to 4, 0x62 to 21, 0x61 to 49, 0x5E to 6)

    /** Body offset of the content of each group, walked from the start; the walk stops at an unknown tag or a cut group. */
    fun groups(body: ByteArray): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        var at = 0
        while (at < body.size) {
            val tag = body[at].toInt() and 0xFF
            val size = GROUP_BYTES[tag] ?: break
            if (at + 1 + size > body.size) break
            out.putIfAbsent(tag, at + 1)
            at += 1 + size
        }
        return out
    }

    /** Today's cardio load from group 0x5B, dated [date] (the read's day); null without the group or without any value. */
    fun cardio(body: ByteArray?, date: LocalDate): CardioStatus? {
        if (body == null) return null
        val at = groups(body)[TAG_CARDIO] ?: return null
        return H5600BodyDecoder.cardioBlock(body, at, date)
    }

    /**
     * The times the watch gave its step reminder on [day], the read's local day (group 0x61), on the wall clock of [zone],
     * in order; empty without the group.
     */
    fun stepReminders(body: ByteArray?, day: LocalDate, zone: ZoneId): List<LocalTime> {
        if (body == null) return emptyList()
        val at = groups(body)[TAG_STEP_REMINDERS] ?: return emptyList()
        return reminderTimes(body, at, day, zone)
    }

    /**
     * Up to 24 BCD pairs from [at], the minute first and then the hour, in UTC like the watch's other times; each comes out
     * as the local time of [day] in [zone] ([localTime]). A pair that is no time (a no-data mark) is left out. Shared with
     * the closed days of section 0x63, whose record holds the same group.
     */
    internal fun reminderTimes(bytes: ByteArray, at: Int, day: LocalDate, zone: ZoneId): List<LocalTime> =
        (0 until STEP_REMINDER_SLOTS).mapNotNull { i ->
            val p = at + i * 2
            if (p + 1 >= bytes.size) return@mapNotNull null
            val minute = Bcd.byte(bytes[p]) ?: return@mapNotNull null
            val hour = Bcd.byte(bytes[p + 1]) ?: return@mapNotNull null
            if (hour < 24 && minute < 60) localTime(LocalTime.of(hour, minute), day, zone) else null
        }.distinct().sorted()

    /**
     * The wall clock in [zone] of a moment of the local day [day] of which only the UTC time of day [utc] is known. Its UTC
     * date can be the day before or after: the one that falls on [day] counts, with the zone's offset at that moment, so
     * the hours before and after a clock change each get their own. Where two fall on [day] (the day of 25 hours) the one of
     * the same UTC date is taken; where none does (the day of 23 hours) the time wraps within the day.
     */
    fun localTime(utc: LocalTime, day: LocalDate, zone: ZoneId): LocalTime {
        val sameDate = H5600SleepDecoder.local(day.atTime(utc), zone)
        val onDay = if (sameDate.toLocalDate() == day) sameDate
        else listOf(-1L, 1L).map { H5600SleepDecoder.local(day.plusDays(it).atTime(utc), zone) }.firstOrNull { it.toLocalDate() == day }
        return (onDay ?: sameDate).toLocalTime()
    }

    /**
     * The zone for the times of a record of [day] that carries its own zone byte ([quarterHours], null: none): [zone],
     * unless the byte says the watch was in another one that day, then the byte's offset. A byte that is one of [zone]'s
     * offsets on [day], or its standard time (whether the byte counts summer time is not known), is [zone] itself: its
     * rules know the hour of a clock change, and today's times, which have no byte, are read with them too.
     */
    internal fun zoneOf(day: LocalDate, quarterHours: Int?, zone: ZoneId): ZoneId {
        val own = quarterHours?.takeIf { it in ZONE_QUARTERS }?.let { ZoneOffset.ofTotalSeconds(it * QUARTER_SECONDS) } ?: return zone
        val from = day.atStartOfDay(zone).toInstant()
        val last = day.plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1)
        val rules = zone.rules
        return if (own == rules.getOffset(from) || own == rules.getOffset(last) || own == rules.getStandardOffset(from)) zone else own
    }

    /** UTC-12 to UTC+14. */
    private val ZONE_QUARTERS = -48..56
    private const val QUARTER_SECONDS = 15 * 60
}
