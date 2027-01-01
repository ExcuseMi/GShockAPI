package org.avmedia.gshockapi.driver

import java.io.File
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.io.ActivityFaceCodec
import org.avmedia.gshockapi.io.ActivityModels
import org.avmedia.gshockapi.io.ActivityScreenListCodec
import org.avmedia.gshockapi.io.HeartRateFlagsCodec
import org.avmedia.gshockapi.io.NotificationSoundCodec
import org.avmedia.gshockapi.io.PhysicalSettingsCodec
import org.avmedia.gshockapi.io.ProfileCodec
import org.avmedia.gshockapi.io.ProgramTimerCodec
import org.avmedia.gshockapi.io.RunMeasurementCodec
import org.avmedia.gshockapi.io.SettingsIOFunctional
import org.avmedia.gshockapi.io.SmartAlarmCodec
import org.avmedia.gshockapi.io.StrideResetCodec
import org.avmedia.gshockapi.io.TideSettingCodec
import org.avmedia.gshockapi.io.TideUserPointCodec
import org.avmedia.gshockapi.io.TimerNameCodec
import org.avmedia.gshockapi.io.TrainingAlertCodec
import org.avmedia.gshockapi.io.WatchFaceCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every setting the H5600 family can be given changes only its own bits: written into a made-up frame with all other
 * bits set, and into one with all others clear. The bits are written out here by hand, not taken from the code. Bytes
 * that must hold a value the frame's layout allows (an hour, a BCD digit, a known choice) hold a high or a low one.
 */
class H5600OwnBitsTest {
    private val file = DataFile.load(File("src/main/resources/" + Drivers.H5600_FILE).readText()).getOrThrow()
    private val driver = H5600Driver(file)

    private fun frame(code: Int, vararg v: Int) = byteArrayOf(code.toByte()) + v.map { it.toByte() }.toByteArray()
    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
    private fun fill(n: Int, v: Int) = IntArray(n) { v }

    /** Per code: all other bits set, all others clear. */
    private val frames: Map<Int, List<ByteArray>> = mapOf(
        0x13 to listOf(frame(0x13, 0xFF, 0xF1, *fill(9, 0xFF), 0xFF, 23, 59, 23, 59), frame(0x13, *fill(16, 0))),
        // The values of the profile are stored inverted; inches and pounds with bit 0x04, centimetres and kilograms without.
        0x45 to listOf(
            ProfileCodec.flip(frame(0x45, 0xFF, 0x70, 0x00, 0x80, 0x01, 0x99, 0x19, 0x12, 0x31, 0xFF, 0xFF)),
            ProfileCodec.flip(frame(0x45, 0x00, 0x70, 0x01, 0x70, 0x00, 0x00, 0x20, 0x01, 0x01, 0x00, 0x00)),
        ),
        0x41 to listOf(frame(0x41, 0xFE, 0xFF, 0xFF, 0xFF, 0xFF), frame(0x41, 0, 0, 0, 0, 0)),
        0x4F to listOf(frame(0x4F, 6, 23, 59, 23, 59, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF), frame(0x4F, *fill(10, 0))),
        0x43 to listOf(frame(0x43, 0xFF, 0xFF, 0x01, *fill(13, 0xFF)), frame(0x43, 100, *fill(15, 0))),
        0x18 to listOf(frame(0x18, 23, 59, 59, *fill(11, 0xFF)), frame(0x18, *fill(14, 0))),
        0x50 to listOf(frame(0x50, 23, 59, 0xFF, 0xFF, 0xFF), frame(0x50, 0, 0, 0, 0, 0)),
        0x51 to listOf(frame(0x51, 0xFF, 0xFF, 0xFF, 19, 0xFF, 0xFF), frame(0x51, *fill(6, 0))),
        0x42 to listOf(frame(0x42, 0xFA, 0xFF, 0xFF, 0xFF, 0xFF, 3, 0xFF), frame(0x42, *fill(7, 0))),
        0x3D to listOf(frame(0x3D, 0x30, 0xFD, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, *fill(10, 0xFF)), frame(0x3D, 0x30, *fill(16, 0))),
        0x53 to listOf(frame(0x53, 1, 2, 6, *fill(11, 0), *fill(5, 0xFF)), frame(0x53, 3, 2, *fill(12, 0), *fill(5, 0))),
        0x52 to listOf(frame(0x52, *(1..19).toList().toIntArray()), frame(0x52, 1, *fill(18, 0))),
    )

    private class Row(val code: Int, val bits: Map<Int, Int>, val values: List<Any>)

    private fun whole(bytes: IntRange) = bytes.associateWith { 0xFF }
    private val onOff = listOf<Any>(true, false)
    private val times = listOf<Any>(TimeOfDay(0, 0), TimeOfDay(23, 59), TimeOfDay(7, 30))
    private val modes = listOf<Any>("off", "custom_per_event", "on")
    private fun flag(code: Int, byte: Int, mask: Int, values: List<Any> = onOff) = Row(code, mapOf(byte to mask), values)

    /** Setting, frame, bits it may change, values. */
    private val table: Map<String, Row> = mapOf(
        "time.format" to flag(0x13, 1, 0x01, listOf("12h", "24h")),
        "light.auto_light" to flag(0x13, 1, 0x04),
        "light.duration" to flag(0x13, 2, 0x0F, listOf("short", "long")),
        "units.length" to flag(0x13, 12, 0x01, listOf("km", "miles")),
        "steps.reminder" to flag(0x13, 12, 0x02),
        "sound.button_tone" to flag(0x13, 12, 0x04),
        "sound.button_vibration" to flag(0x13, 12, 0x08),
        "sound.hourly_signal" to flag(0x13, 12, 0x20),
        "sensors.wear_detection" to flag(0x13, 12, 0x40),
        "sleep.night_start" to Row(0x13, whole(13..14), times),
        "sleep.night_end" to Row(0x13, whole(15..16), times),
        "profile.sex" to flag(0x45, 1, 0x01, listOf("male", "female")),
        "profile.wrist_side" to flag(0x45, 1, 0x02, listOf("left", "right")),
        "profile.weight_unit" to flag(0x45, 1, 0x08, listOf("kg", "lb")),
        "profile.energy_unit" to flag(0x45, 1, 0x10, listOf("kcal", "kj")),
        "profile.height_cm" to Row(0x45, whole(2..3), listOf(150, 188)),
        "profile.weight_kg" to Row(0x45, whole(4..5), listOf(55, 120)),
        "profile.birth_date" to Row(0x45, whole(6..9), listOf("1955-05-05", "2001-10-29")),
        "hr.measurement" to flag(0x41, 1, 0x03, listOf("off", "activities", "always")),
        "fitness.training_background" to flag(0x4F, 1, 0xFF, listOf("not_set", "regular", "pro")),
        "sleep.bedtime" to Row(0x4F, whole(2..3), times),
        "sleep.wake_up" to Row(0x4F, whole(4..5), times),
        "hr.max_by_you" to flag(0x4F, 6, 0x01),
        "hr.resting_by_you" to flag(0x4F, 6, 0x02),
        "fitness.vo2max_by_you" to flag(0x4F, 6, 0x04),
        // A value by hand also sets its "by you" bit.
        "hr.max" to Row(0x4F, mapOf(7 to 0xFF, 6 to 0x01), listOf(100, 220)),
        "hr.resting" to Row(0x4F, mapOf(8 to 0xFF, 6 to 0x02), listOf(30, 120)),
        "fitness.vo2max" to Row(0x4F, mapOf(9 to 0xFF, 6 to 0x04), listOf(10, 95)),
        "steps.goal" to Row(0x43, whole(1..3), listOf(100, 200_000)),
        "targets.monthly_run_distance" to Row(0x43, whole(6..8), listOf(0, 10_000)),
        "targets.monthly_run_time" to Row(0x43, whole(9..10), listOf(0, 12_000)),
        "timer.countdown" to Row(0x18, whole(1..3), listOf(1, 3599, 3600)),
        "breathing.duration_min" to flag(0x18, 5, 0xFF, listOf(2, 20)),
        "smart_alarm.time" to Row(0x50, whole(1..2), times),
        // Off clears the snooze too.
        "smart_alarm.on" to flag(0x50, 3, 0x03),
        "smart_alarm.snooze" to flag(0x50, 3, 0x02),
        "smart_alarm.window" to flag(0x50, 4, 0xFF, listOf(15, 60)),
        "face.number" to flag(0x51, 1, 0xFF, listOf(1, 4)),
        "face.custom_item" to flag(0x51, 4, 0xFF, listOf("steps", "moon_age")),
        "sound.mode" to flag(0x42, 1, 0x0F, listOf("all_off", "sound_only", "custom", "vibe_only", "all_on")),
        "notifications.sound" to flag(0x42, 1, 0x03, modes),
        "notifications.vibration" to flag(0x42, 1, 0x0C, modes),
        "notifications.pattern" to flag(0x42, 6, 0xFF, listOf("mute", "pattern_c")),
        // Byte 1 is the command of the write.
        "notifications.language" to Row(0x3D, mapOf(1 to 0xFF, 2 to 0x03), listOf("left_to_right", "right_to_left")),
        "notifications.off_at_night" to Row(0x3D, mapOf(1 to 0xFF, 7 to 0x07), listOf("always", "except_training", "except_night", "except_training_or_night", "off")),
        "notifications.popup_size" to Row(0x3D, mapOf(1 to 0xFF, 17 to 0x01), listOf("simple", "full")),
        "watch.modes" to Row(0x52, whole(1..19), listOf(listOf(1, 9, 5), (1..19).toList())),
        "activities.running" to Row(0x53, whole(1..14), onOff),
        "activities.walking" to Row(0x53, whole(1..14), onOff),
        "activities.gym_workout" to Row(0x53, whole(1..14), onOff),
        "activities.interval_timer" to Row(0x53, whole(1..14), onOff),
    )

    private fun check(what: String, before: ByteArray, after: ByteArray?, bits: Map<Int, Int>) {
        assertNotNull("$what refused on ${hex(before)}", after)
        assertEquals("$what changed the size", before.size, after!!.size)
        for (i in before.indices) {
            val stray = (before[i].toInt() xor after[i].toInt()) and 0xFF and (bits[i] ?: 0).inv()
            assertEquals("$what: stray bits %02X in byte $i of ${hex(before)}, written ${hex(after)}".format(stray), 0, stray)
        }
    }

    @Test fun everySettingChangesOnlyItsOwnBits() {
        for ((key, row) in table) {
            val s = driver.frameSetting(key)
            assertNotNull("no setting $key", s)
            assertEquals("$key: the code", row.code, s!!.code)
            assertTrue("$key: the checked write lets it change ${row.bits.keys}", s.touched.containsAll(row.bits.keys))
            for (f in frames.getValue(row.code)) for (v in row.values) {
                // The snooze needs the alarm on.
                val before = if (key == "smart_alarm.snooze" && f[3].toInt() == 0) f.copyOf().also { it[3] = 1 } else f
                val after = s.encode(before, v)
                check("$key = $v", before, after, row.bits)
                // The bit that was asked is the bit that is read back.
                assertEquals("$key = $v read back", v, s.decode(after!!))
            }
        }
    }

    /** A setting added later cannot be left out of the table. */
    @Test fun theTableHoldsEveryWritableSetting() {
        val all = file.settings.values.filter { it.type != "records" }.map { it.key } + "watch.modes" + "timer.countdown" +
            file.capabilities.filter { it.startsWith("profile.") || it.startsWith("activities.") }
        assertEquals(emptySet<String>(), all.toSet() - table.keys)
        assertEquals("settings without a layout", emptySet<String>(), table.keys.filter { driver.frameSetting(it) == null }.toSet())
    }

    private fun each(what: String, frames: List<ByteArray>, bits: Map<Int, Int>, change: (ByteArray) -> ByteArray?) =
        frames.forEach { check(what, it, change(it), bits) }

    private fun flags(what: String, frames: List<ByteArray>, byte: Int, mask: Int, change: (ByteArray, Boolean) -> ByteArray?) =
        listOf(true, false).forEach { on ->
            each("$what $on", frames, mapOf(byte to mask)) { change(it, on) }
            frames.forEach { assertEquals("$what $on", on, change(it, on)!![byte].toInt() and mask != 0) }
        }

    @Test fun theWorkoutSettingsChangeOnlyTheirOwnBits() {
        val run = listOf(frame(0x40, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF), frame(0x40, 0, 0, 0, 0, 0, 0))
        flags("auto lap", run, 1, 0x01, RunMeasurementCodec::withAutoLap)
        flags("auto pause", run, 1, 0x02, RunMeasurementCodec::withAutoPause)
        flags("training alerts", run, 1, 0x04, RunMeasurementCodec::withTrainingAlerts)
        flags("phone location", run, 1, 0x08, RunMeasurementCodec::withPhoneLocation)
        for (v in listOf(1, 100)) each("lap distance $v", run, whole(2..3)) { RunMeasurementCodec.withLapDistance(it, v) }
        for (v in 0..1) each("lap screen $v", run, whole(5..5)) { RunMeasurementCodec.withLapScreen(it, v) }

        val heart = frames.getValue(0x41)
        flags("in zone notice", heart, 1, 0x04, HeartRateFlagsCodec::withInZoneNotice)
        flags("use target", heart, 1, 0x08, HeartRateFlagsCodec::withUseTarget)
        flags("zone alert", heart, 1, 0x10, HeartRateFlagsCodec::withZoneAlert)
        for (v in listOf(1, 5)) each("zone $v", heart, whole(2..2)) { HeartRateFlagsCodec.withZone(it, v) }

        // The repeats are counts: 255 is one of them.
        val alerts = listOf(frame(0x55, *fill(15, 0xFF)), frame(0x55, *fill(15, 0)))
        for (v in listOf(0, 3, 255)) {
            each("time repeat $v", alerts, whole(1..1)) { TrainingAlertCodec.withTimeRepeat(it, v) }
            each("distance repeat $v", alerts, whole(6..6)) { TrainingAlertCodec.withDistanceRepeat(it, v) }
            each("calories repeat $v", alerts, whole(11..11)) { TrainingAlertCodec.withCaloriesRepeat(it, v) }
            each("altitude repeat $v", alerts, whole(13..13)) { TrainingAlertCodec.withAltitudeRepeat(it, v) }
        }
        for (v in listOf(1, TrainingAlertCodec.TIME_MAX)) {
            each("time 1 $v", alerts, whole(2..3)) { TrainingAlertCodec.withTimeInterval(it, 1, v) }
            each("time 2 $v", alerts, whole(4..5)) { TrainingAlertCodec.withTimeInterval(it, 2, v) }
        }
        val stride = listOf(frame(0x57, *fill(15, 0xFF)), frame(0x57, *fill(15, 0)))
        each("stride reset", stride, whole(1..1), StrideResetCodec::withReset)
    }

    @Test fun theIntervalTimerAndTheWorkoutScreensChangeOnlyTheirOwnBytes() {
        // Seconds and minutes are BCD, the kind byte is anything.
        val timers = listOf(frame(0x2A, 0xFF, *IntArray(15) { if (it % 3 == 2) 0xFF else 0x59 }), frame(0x2A, *fill(16, 0)))
        for (v in listOf(1, 10)) each("repeat $v", timers, whole(1..1)) { ProgramTimerCodec.withRepeat(it, v) }
        for (n in 1..ProgramTimerCodec.TIMERS) for ((m, s) in listOf(0 to 1, 59 to 58)) {
            val at = 2 + 3 * (n - 1)
            each("timer $n $m:$s", timers, whole(at..at + 1)) { ProgramTimerCodec.withTimer(it, n, m, s) }
        }
        val names = listOf(frame(0x44, 5, *fill(18, 0x5A)), frame(0x44, 1, *fill(18, 0)))
        for (v in listOf("", "A", "ABCDEFGHIJKLMN")) each("timer name '$v'", names, whole(2..19)) { TimerNameCodec.withName(it, v) }

        val screens = listOf(frame(0x58, 1, *fill(9, 0xFF), *fill(8, 0xFF)), frame(0x58, 1, *fill(17, 0)))
        for (v in listOf(listOf(1), listOf(1, 2, 3, 5, 4, 9))) each("screens $v", screens, whole(2..10)) { ActivityScreenListCodec.encode(it, 1, v) }

        val item = ActivityModels.screenItems(ActivityModels.H5600, 1).last()
        val faces = listOf(frame(0x4E, 1, *fill(9, item)), frame(0x4E, 1, *fill(9, 0)))
        for (s in 0 until ActivityFaceCodec.SCREENS) for (a in ActivityFaceCodec.MAIN..ActivityFaceCodec.SUB1) {
            val at = 2 + 3 * s + a
            each("screen $s area $a", faces, whole(at..at)) { ActivityFaceCodec.withItem(it, 1, s, a, 1) }
        }
    }

    @Test fun theAlertsTheTideAndTheFaceChangeOnlyTheirOwnBits() {
        val sounds = frames.getValue(0x42)
        for (e in NotificationSoundCodec.EVENTS.indices) {
            flags("sound of event $e", sounds, 2 + e / 8, 1 shl e % 8) { f, on -> NotificationSoundCodec.withSoundEvent(f, e, on) }
            flags("vibration of event $e", sounds, 4 + e / 8, 1 shl e % 8) { f, on -> NotificationSoundCodec.withVibrationEvent(f, e, on) }
        }
        val tide = listOf(frame(0x2E, 2, *fill(8, 0xFF)), frame(0x2E, 2, *fill(8, 0)))
        for (v in 0..4) each("tide source $v", tide, whole(2..2)) { TideSettingCodec.withSource(it, v) }
        for (v in listOf(1, 0xFFFE)) each("tide port $v", tide, whole(5..6)) { TideSettingCodec.withAppPort(it, v) }
        flags("feet", tide, 7, 0x01, TideSettingCodec::withFeet)
        // Summer time is bit 0 of the last byte; the rest of that byte is not known.
        for (summer in listOf(true, false)) for (n in 1..TideUserPointCodec.POINTS) {
            val points = listOf(frame(0x2E, 2 + n, *fill(17, 0xFF)), frame(0x2E, 2 + n, *fill(17, 0)))
            val point = TideUserPointCodec.Point(12, 34, -12.5, 101.25, -3.5f, summer)
            each("own point $n", points, whole(2..15) + (16 to 0x01)) { TideUserPointCodec.withPoint(it, n, point) }
            points.forEach { assertEquals(point, TideUserPointCodec.parse(TideUserPointCodec.withPoint(it, n, point)!!, n)) }
        }
        for (f in frames.getValue(0x51)) check("item in slot 3", f, WatchFaceCodec.withTopRight(f, 10), whole(4..4))
    }

    @Test fun theAlarmsChangeOnlyOnOneTimeAndTheirTime() {
        val spec = file.settings.getValue("alarms")
        // Per alarm: 0x40 on, 0x20 one time; the second byte is written as 0x40, the watch answers 00 there; hour, minute.
        fun bits(n: Int) = (0 until n).flatMap { i -> listOf(1 + 4 * i to 0x60, 2 + 4 * i to 0xFF, 3 + 4 * i to 0xFF, 4 + 4 * i to 0xFF) }.toMap()
        for ((code, n) in listOf(0x15 to 1, 0x16 to 3)) for (b in listOf(0xFF, 0x00)) for (on in listOf(true, false)) {
            val f = frame(code, *IntArray(4 * n) { if (it % 4 < 2) b else 0 }, b, b)
            val slots = List(n) { DataDriver.fields(AlarmSlot(23, 59, on, oneTime = on)) }
            val after = DataSettingCodec.encodeRecords(spec, f, slots)
            check("alarms $on", f, after, bits(n))
            assertEquals(List(n) { on }, DataSettingCodec.decodeRecords(spec, after!!)!!.map { it["enabled"] })
        }
    }

    @Test fun theWorldCitysDstStateLeavesTheHomeCityAndTheUnknownFlags() {
        val city = WorldCityFrames.Placed(0x0119, 0x24, 4, 0, 0, "TOKYO", null)
        for (b in listOf(0xFF, 0x00)) {
            val f = frame(0x1D, 0, 1, *fill(6, b), *fill(6, 0xFF))
            check("world city", f, WorldCityFrames.dstState(f, 1, city), mapOf(4 to 0x03) + whole(7..8))
        }
    }

    /** The settings object of the older screens, which goes through the same frame. */
    @Test fun theOldSettingsWriteChangesOnlyKnownBitsOfThisFamily() {
        val info = WatchInfo.infoFor("CASIO DW-H5600")
        val rows = listOf(
            Triple("timeFormat", 1 to 0x01, listOf<Any>("12h", "24h")), Triple("autoLight", 1 to 0x04, onOff), Triple("lightDuration", 2 to 0x01, listOf<Any>("2s", "4s")),
            Triple("buttonTone", 12 to 0x04, onOff), Triple("keyVibration", 12 to 0x08, onOff), Triple("hourlyChime", 12 to 0x20, onOff),
            // Not on this family: nothing changes.
            Triple("powerSavingMode", 1 to 0, onOff), Triple("DnD", 1 to 0, onOff), Triple("dateFormat", 4 to 0, listOf<Any>("DD:MM", "MM:DD")),
            Triple("language", 5 to 0, listOf<Any>("German")), Triple("font", 8 to 0, listOf<Any>("Classic", "Standard")),
        )
        for (f in frames.getValue(0x13)) for ((name, own, values) in rows) for (v in values) {
            val ints = IntArray(f.size) { f[it].toInt() and 0xFF }
            val out = SettingsIOFunctional.applyTo(ints, mapOf(name to v), info)
            check("$name = $v", f, ByteArray(out.size) { out[it].toByte() }, mapOf(own))
        }
    }

    /** The codecs beside the data file write the same bits. */
    @Test fun theOtherCodecsOfTheSameFramesAgree() {
        flags("smart alarm snooze", listOf(frame(0x50, 23, 59, 0xFF, 0xFF, 0xFF), frame(0x50, 0, 0, 1, 0, 0)), 3, 0x02, SmartAlarmCodec::withSnooze)
        flags("highest heart rate by you", frames.getValue(0x4F), 6, 0x01) { f, on -> PhysicalSettingsCodec.withByUser(f, PhysicalSettingsCodec.Measured.MAX_HR, on) }
    }
}
