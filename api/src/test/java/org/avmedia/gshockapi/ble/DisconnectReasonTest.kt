package org.avmedia.gshockapi.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisconnectReasonTest {
    @Test fun onlyADisconnectInTheLibrarysStateLineGivesAStatus() {
        assertEquals(19, DisconnectReason.statusOfDisconnect("[Callback] Connection state changed with status: 19 and new state: 0 (DISCONNECTED)"))
        assertEquals(8, DisconnectReason.statusOfDisconnect("[Callback] Connection state changed with status: 8 and new state: 0 (DISCONNECTED)"))
        assertNull(DisconnectReason.statusOfDisconnect("[Callback] Connection state changed with status: 0 and new state: 2 (CONNECTED)"))
        assertNull(DisconnectReason.statusOfDisconnect("Error: (0x13): GATT CONN TERMINATE PEER USER"))
    }

    @Test fun theLineSaysWhoEndedItAndTheLinkAtThatMoment() {
        assertEquals(
            "Link ended: status 0x13, the watch ended the connection; link interval 30 ms, latency 0, timeout 15 s",
            DisconnectReason.line(0x13, 30.0, 0, 1500),
        )
        assertEquals(
            "Link ended: status 0x16, the phone ended the connection (this app or Android); no link interval reported",
            DisconnectReason.line(0x16, null, null, null),
        )
        assertEquals(true, DisconnectReason.line(0x08, 390.0, 4, 1500).startsWith("Link ended: status 0x08, supervision timeout"))
        assertEquals("status 0x77, reason not known", DisconnectReason.text(0x77))
    }
}
