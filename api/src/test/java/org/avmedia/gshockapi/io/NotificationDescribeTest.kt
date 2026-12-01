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
        val n = AppNotification(NotificationType.MESSAGE, "20261201T100500", "A", "x".repeat(45), "y", id = 1)
        assertEquals(true, AppNotificationIOFunctional.describe(frame(n)).endsWith("; over the watch's limit: title"))
    }
}
