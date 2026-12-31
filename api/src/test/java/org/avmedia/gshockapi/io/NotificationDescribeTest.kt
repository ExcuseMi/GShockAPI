package org.avmedia.gshockapi.io

import org.avmedia.gshockapi.AppNotification
import org.avmedia.gshockapi.NotificationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NotificationDescribeTest {
    private fun frame(n: AppNotification) =
        AppNotificationIOFunctional.xorEncodeBuffer(AppNotificationIOFunctional.encodeNotificationPacket(n), 0xFF)

    @Test
    fun sizesAndNoWords() {
        val n = AppNotification(NotificationType.CALENDAR, "20261201T100500", "Calendar", "Standup", "10:15 · Microsoft Teams Meeting", id = 258)
        val d = AppNotificationIOFunctional.describe(frame(n))
        assertEquals("id 258, add, alert, CALENDAR, time 20261201T100500, app 8 B, title 7 B, short 0 B, text 32 B", d)
        assertFalse(d.contains("Standup"))
    }

    @Test
    fun saysWhatIsOverTheWatchLimit() {
        // The encoder cuts each field, so a frame over the limit is built by hand here: a title of 45 bytes.
        val n = AppNotification(NotificationType.MESSAGE, "20261201T100500", "A", "x".repeat(40), "y", id = 1)
        val plain = AppNotificationIOFunctional.encodeNotificationPacket(n)
        val at = 22 + 2 + 1
        val long = plain.copyOfRange(0, at) + byteArrayOf(45, 0) + ByteArray(45) { 'x'.code.toByte() } + plain.copyOfRange(at + 2 + 40, plain.size)
        assertEquals(true, AppNotificationIOFunctional.describe(AppNotificationIOFunctional.xorEncodeBuffer(long, 0xFF)).endsWith("; over the watch's limit: title"))
    }

    /** The frame can be made again from its log line: every byte but the words. */
    @Test fun withoutWordsHasEveryByteButTheWords() {
        val f = AppNotificationIOFunctional
        fun inv(b: ByteArray) = f.xorEncodeBuffer(b, 0xFF)
        val n = org.avmedia.gshockapi.AppNotification(org.avmedia.gshockapi.NotificationType.MESSAGE, "20261201T090000", "App", "Secret", "", id = 300)
        val raw = f.encodeNotificationPacket(n, event = 1, flags = 0)
        val head = raw.take(22).joinToString(" ") { "%02X".format(it) }
        assertEquals("$head 03 00 <3> 06 00 <6> 00 00 00 00", f.withoutWords(inv(raw)).replace("<0>", ""))
        assertEquals(List(30) { "00" }.toMutableList().also { it[0] = "2C"; it[1] = "01"; it[4] = "02" }.joinToString(" "), f.withoutWords(inv(f.encodeDeletePacket(300))))
        assertEquals("not readable (25 bytes)", f.withoutWords(inv(raw.copyOf(25))))
    }
}
