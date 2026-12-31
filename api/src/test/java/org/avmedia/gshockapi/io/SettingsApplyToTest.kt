package org.avmedia.gshockapi.io

import org.avmedia.gshockapi.WatchInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/** [SettingsIOFunctional.applyTo] (upstream 3e55450): only the owned bits of a read 0x13 frame change. */
class SettingsApplyToTest {
    private val info = WatchInfo.infoFor("CASIO DW-H5600")

    // Byte 12: length unit miles (0x01), step reminder (0x02), sound (0x04); bytes 13 to 16 the night window.
    private val read = intArrayOf(0x13, 0x00, 0x30, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x07, 22, 30, 6, 45)

    @Test
    fun a_field_change_keeps_the_bytes_the_model_does_not_own() {
        val out = SettingsIOFunctional.applyTo(read, mapOf("hourlyChime" to true, "buttonTone" to false), info)
        assertEquals(0x03 or 0x20, out[12])
        assertEquals(listOf(22, 30, 6, 45), out.copyOfRange(13, 17).toList())
        assertEquals(0x30, out[2])
    }

    @Test
    fun the_button_tone_and_vibration_change_byte_12_only() {
        // Byte 1 with and without bit 0x02, which is not known on this family: it stays as read.
        for (byte1 in listOf(0x01, 0x03, 0x04)) {
            val frame = read.copyOf().also { it[1] = byte1 }
            for (field in listOf("buttonTone" to 0x04, "keyVibration" to 0x08)) for (on in listOf(true, false)) {
                val out = SettingsIOFunctional.applyTo(frame, mapOf(field.first to on), info)
                val expected = frame.copyOf().also { it[12] = if (on) it[12] or field.second else it[12] and field.second.inv() }
                assertEquals("$byte1 $field $on", expected.toList(), out.toList())
            }
        }
    }

    @Test
    fun a_whole_frame_of_this_family_leaves_the_tone_bit_of_byte_1_clear() {
        val off = SettingsIOFunctional.encode(json(false), info)
        assertEquals(0, off[1].toInt() and 0x02)
        assertEquals(0, off[12].toInt() and 0x04)
        assertEquals(0x04, SettingsIOFunctional.encode(json(true), info)[12].toInt() and 0x04)
    }

    @Test
    fun other_models_keep_the_tone_off_bit_of_byte_1() {
        val other = WatchInfo.infoFor("CASIO GMW-B5000")
        val frame = read.copyOf().also { it[1] = 0 }
        assertEquals(0x02, SettingsIOFunctional.applyTo(frame, mapOf("buttonTone" to false), other)[1])
        assertEquals(0x02, SettingsIOFunctional.encode(json(false), other)[1].toInt() and 0x02)
    }

    private fun json(tone: Boolean) = org.json.JSONObject(com.google.gson.Gson().toJson(org.avmedia.gshockapi.model.Settings(buttonTone = tone, autoLight = true)))

    @Test
    fun the_settings_read_back_change_nothing() {
        val decoded = SettingsIOFunctional.decode(read.toHex(), info).getOrThrow()
        val fields = mapOf(
            "timeFormat" to decoded.timeFormat, "buttonTone" to decoded.buttonTone, "keyVibration" to decoded.keyVibration,
            "hourlyChime" to decoded.hourlyChime, "autoLight" to decoded.autoLight, "powerSavingMode" to decoded.powerSavingMode,
            "lightDuration" to decoded.lightDuration, "dateFormat" to decoded.dateFormat, "language" to decoded.language,
        )
        assertEquals(read.toList(), SettingsIOFunctional.applyTo(read, fields, info).toList())
    }
}
