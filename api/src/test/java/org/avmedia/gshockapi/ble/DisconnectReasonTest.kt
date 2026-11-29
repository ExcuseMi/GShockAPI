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

    /** The watch hangs up (0x13) about 51 s after the last frame of a transfer: logged as expected, not as a problem. */
    @Test fun aHangUpSoonAfterATransferIsTheWatchsOwnEnd() {
        assertEquals(true, DisconnectReason.afterTransfer(0x13, 51_000L))
        assertEquals(false, DisconnectReason.afterTransfer(0x13, DisconnectReason.AFTER_TRANSFER_MS + 1))
        assertEquals(false, DisconnectReason.afterTransfer(0x13, null))
        assertEquals(false, DisconnectReason.afterTransfer(0x08, 51_000L))
        val t = 10_000_000L
        DisconnectReason.onTransferEnded(t)
        assertEquals(
            "Link ended: status 0x13, the watch ended the link after the transfer, as it does (51 s after it); link interval 390 ms, latency 4, timeout 15 s",
            DisconnectReason.onDisconnect(0x13, t + 51_000L, 390.0, 4, 1500),
        )
        assertEquals(true, DisconnectReason.endedAfterTransfer(t + 52_000L))
        assertEquals("only for the drop being handled", false, DisconnectReason.endedAfterTransfer(t + 51_000L + 60_000L))
        // A hang-up long after the transfer, or a supervision timeout right after it: a link problem as before.
        assertEquals(true, DisconnectReason.onDisconnect(0x13, t + 5 * 60_000L, null, null, null).startsWith("Link ended: status 0x13, the watch ended the connection"))
        assertEquals(false, DisconnectReason.endedAfterTransfer(t + 5 * 60_000L))
        DisconnectReason.onDisconnect(0x08, t + 10_000L, null, null, null)
        assertEquals(false, DisconnectReason.endedAfterTransfer(t + 10_000L))
        DisconnectReason.lastTransferEndMs = 0L
    }
}
