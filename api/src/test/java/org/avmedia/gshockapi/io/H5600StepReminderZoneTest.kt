package org.avmedia.gshockapi.io

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The step reminder times (group 0x61) are UTC on the watch and come out on the wall clock of the day, today and in the
 * closed days alike. Made-up times; the expected ones are worked out by hand.
 */
class H5600StepReminderZoneTest {
    private val winter = LocalDate.of(2026, 1, 15)
    private val summer = LocalDate.of(2026, 7, 15)
    private val brussels = ZoneId.of("Europe/Brussels")
    private val newYork = ZoneId.of("America/New_York")
    private val kathmandu = ZoneId.of("Asia/Kathmandu")
    private val none = 0xFE

    private fun t(text: String) = LocalTime.parse(text)

    private fun bcd(v: Int) = ((v / 10 shl 4) or v % 10).toByte()

    /** Group 0x61: its tag, each time as minute and hour, the rest no data, one padding byte. */
    private fun group(vararg utc: String): ByteArray {
        val pairs = utc.map(::t).flatMap { listOf(bcd(it.minute), bcd(it.hour)) }.toByteArray()
        return byteArrayOf(0x61) + pairs + ByteArray(49 - pairs.size) { none.toByte() }
    }

    private fun today(day: LocalDate, zone: ZoneId, vararg utc: String) = H5600CurrentValues.stepReminders(group(*utc), day, zone).map { it.toString() }

    /** A closed day of [day] with zone byte [quarters] and nothing but its reminders. */
    private fun closed(day: LocalDate, quarters: Int, zone: ZoneId, vararg utc: String): List<String> {
        val r = ByteArray(H5600HealthDecoder.CLOSED_DAY_BYTES) { none.toByte() }
        r[0] = bcd(day.year - 2000); r[1] = bcd(day.monthValue); r[2] = bcd(day.dayOfMonth); r[3] = quarters.toByte()
        group(*utc).copyInto(r, 48)
        val d = H5600HealthDecoder.closedDays(r, zone).single()
        assertEquals("the day stays the record's", day, d.date)
        return d.stepReminders.map { it.toString() }
    }

    @Test
    fun aTimeIsGivenOnTheWallClockOfTheZone() {
        assertEquals(listOf("14:51"), today(winter, brussels, "13:51"))
        assertEquals(listOf("15:51"), today(summer, brussels, "13:51"))
        assertEquals(listOf("08:51"), today(winter, newYork, "13:51"))
        assertEquals(listOf("19:36"), today(winter, kathmandu, "13:51"))
        assertEquals(listOf("19:21"), today(winter, ZoneId.of("Asia/Kolkata"), "13:51"))
        assertEquals(listOf("13:51"), today(winter, ZoneOffset.UTC, "13:51"))
    }

    @Test
    fun aTimeOfTheUtcDayBesideItWrapsWithinTheLocalDayAndTheOrderIsTheLocalOne() {
        assertEquals(listOf("00:20", "10:00"), today(winter, brussels, "09:00", "23:20"))
        assertEquals(listOf("09:30", "21:10"), today(winter, newYork, "02:10", "14:30"))
        assertEquals(listOf("04:15", "23:30"), today(winter, kathmandu, "17:45", "22:30"))
    }

    @Test
    fun aClosedDayHasTheTimesTodayHad() {
        val utc = arrayOf("09:02", "13:51", "20:40")
        assertEquals(today(winter, brussels, *utc), closed(winter, 4, brussels, *utc))
        assertEquals(today(winter, newYork, *utc), closed(winter, -20, newYork, *utc))
        assertEquals(today(winter, kathmandu, *utc), closed(winter, 23, kathmandu, *utc))
        // Summer: the same whether the byte counts summer time or not.
        assertEquals(today(summer, brussels, *utc), closed(summer, 8, brussels, *utc))
        assertEquals(today(summer, brussels, *utc), closed(summer, 4, brussels, *utc))
    }

    @Test
    fun aClosedDayOfAnotherZoneIsReadWithItsOwnByte() {
        assertEquals(listOf("08:51"), closed(winter, -20, brussels, "13:51"))
        assertEquals(listOf("19:36"), closed(winter, 23, brussels, "13:51"))
    }

    @Test
    fun withoutAZoneByteTheGivenZoneCounts() {
        assertEquals(listOf("14:51"), closed(winter, 0xFE, brussels, "13:51"))
        assertEquals(listOf("14:51"), closed(winter, 0xFF, brussels, "13:51"))
        assertEquals("no zone is that far", listOf("14:51"), closed(winter, 100, brussels, "13:51"))
    }

    /** 2026-03-29: 01:00 UTC is the change from +1 to +2. 2026-10-25: 01:00 UTC is the change back. */
    @Test
    fun onTheDaysOfAClockChangeEachTimeHasTheOffsetOfItsMoment() {
        val spring = LocalDate.of(2026, 3, 29)
        assertEquals(listOf("01:30", "03:30", "12:00"), today(spring, brussels, "00:30", "01:30", "10:00"))
        val autumn = LocalDate.of(2026, 10, 25)
        assertEquals(listOf("02:15", "12:00"), today(autumn, brussels, "00:15", "11:00"))
        // 22:30 UTC falls on this day of 25 hours twice, as 00:30 and as 23:30: the one of the same UTC date.
        assertEquals(listOf("23:30"), today(autumn, brussels, "22:30"))
        // 22:30 UTC is on no moment of the day of 23 hours: it wraps.
        assertEquals(listOf("00:30"), today(spring, brussels, "22:30"))
        for (byte in listOf(4, 8)) {
            assertEquals(listOf("01:30", "12:00"), closed(spring, byte, brussels, "00:30", "10:00"))
            assertEquals(listOf("02:15", "12:00"), closed(autumn, byte, brussels, "00:15", "11:00"))
        }
    }
}
