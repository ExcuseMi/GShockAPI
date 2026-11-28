package org.avmedia.gshockapi.ble

/**
 * Why a connection ended, from the status Android hands to `onConnectionStateChange` (the controller's reason code), for
 * one log line per disconnect: who ended it (the watch, the phone, or nobody: the link was lost).
 */
object DisconnectReason {
    private val STATE_CHANGE = Regex("""Connection state changed with status: (\d+) and new state: (\d+)""")

    /** The status of a "disconnected" state change in a line of the BLE library's own log; null for every other line. */
    fun statusOfDisconnect(libraryLogLine: String): Int? {
        val m = STATE_CHANGE.find(libraryLogLine) ?: return null
        return if (m.groupValues[2] == "0") m.groupValues[1].toIntOrNull() else null
    }

    fun text(status: Int): String = "status 0x%02X, ".format(status) + when (status) {
        0x00 -> "ended as this app asked"
        0x08 -> "supervision timeout: nothing heard from the watch for the link's timeout (out of range, or it went silent)"
        0x13 -> "the watch ended the connection"
        0x14 -> "the watch ended the connection (low resources)"
        0x15 -> "the watch ended the connection (it powers off)"
        0x16 -> "the phone ended the connection (this app or Android)"
        0x22 -> "the watch did not answer a link request in time (response timeout)"
        0x28 -> "a link change came too late (instant passed)"
        0x3B -> "the watch refused the connection parameters"
        0x3D -> "ended for a failed integrity check (MIC failure)"
        0x3E -> "the connection was not established"
        0x85 -> "Android's GATT error 133"
        0x93 -> "the phone gave up connecting"
        else -> "reason not known"
    }

    /** The line for a disconnect with the link's last reported parameters (null: none reported on this connection). */
    fun line(status: Int, intervalMs: Double?, latency: Int?, timeoutUnits: Int?): String {
        val link =
            if (intervalMs == null) "no link interval reported"
            else "link interval %.0f ms".format(intervalMs) +
                (if (latency == null) "" else ", latency $latency") +
                (if (timeoutUnits == null) "" else ", timeout %.0f s".format(timeoutUnits / 100.0))
        return "Link ended: ${text(status)}; $link"
    }
}
