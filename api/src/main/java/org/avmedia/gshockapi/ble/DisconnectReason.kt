package org.avmedia.gshockapi.ble

/**
 * Why a connection ended, from the status Android hands to `onConnectionStateChange` (the controller's reason code), for
 * one log line per disconnect: who ended it (the watch, the phone, or nobody: the link was lost).
 */
object DisconnectReason {
    /**
     * The GBX-H5600 ends the link itself (0x13) about 51 s after the last frame that follows a transfer: its design,
     * not a link problem. A 0x13 this soon after a transfer ended counts as that.
     */
    const val AFTER_TRANSFER_MS = 60_000L

    /** A disconnect: its status, when it came and whether it was the watch's own end after a transfer. */
    data class Ended(val status: Int, val atMs: Long, val afterTransfer: Boolean)

    /** When the last LifeLog, workout or tide transfer ended (phone time, ms); 0 before any. */
    @Volatile var lastTransferEndMs: Long = 0L

    /** The last disconnect this process saw; null before any. */
    @Volatile var last: Ended? = null
        private set

    /** A transfer job ended now. */
    fun onTransferEnded(now: Long = System.currentTimeMillis()) { lastTransferEndMs = now }

    /** The watch ended the link [sinceTransferEndMs] after a transfer, as it does after each one. Pure. */
    fun afterTransfer(status: Int, sinceTransferEndMs: Long?): Boolean =
        status == 0x13 && sinceTransferEndMs != null && sinceTransferEndMs in 0..AFTER_TRANSFER_MS

    /** Keeps a disconnect with [status] at [now] as [last] and gives its log line. */
    fun onDisconnect(status: Int, now: Long, intervalMs: Double?, latency: Int?, timeoutUnits: Int?): String {
        val since = lastTransferEndMs.takeIf { it > 0L }?.let { now - it }
        val expected = afterTransfer(status, since)
        last = Ended(status, now, expected)
        return line(status, intervalMs, latency, timeoutUnits, if (expected) since else null)
    }

    /** The disconnect that is being handled at [now] (within [withinMs]) was the watch's own end after a transfer. */
    fun endedAfterTransfer(now: Long = System.currentTimeMillis(), withinMs: Long = 10_000L): Boolean =
        last?.let { it.afterTransfer && now - it.atMs in 0..withinMs } == true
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

    /**
     * The line for a disconnect with the link's last reported parameters (null: none reported on this connection).
     * [afterTransferMs]: the watch's own end that long after a transfer ([afterTransfer]), said as expected.
     */
    fun line(status: Int, intervalMs: Double?, latency: Int?, timeoutUnits: Int?, afterTransferMs: Long? = null): String {
        val link =
            if (intervalMs == null) "no link interval reported"
            else "link interval %.0f ms".format(intervalMs) +
                (if (latency == null) "" else ", latency $latency") +
                (if (timeoutUnits == null) "" else ", timeout %.0f s".format(timeoutUnits / 100.0))
        val why = if (afterTransferMs != null) "status 0x%02X, the watch ended the link after the transfer, as it does (%d s after it)".format(status, afterTransferMs / 1000) else text(status)
        return "Link ended: $why; $link"
    }
}
