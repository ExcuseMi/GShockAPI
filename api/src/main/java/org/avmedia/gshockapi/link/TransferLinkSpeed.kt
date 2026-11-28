package org.avmedia.gshockapi.link

import org.avmedia.gshockapi.casio.ConnectionKeepAlive

/**
 * The connection interval of one link at the points of a transfer, for the log. The phone asks for no interval: the
 * watch sets it itself (the transfer's kind-4 exchange asks for its short one, the close sequence for its long one).
 *
 * Up to 0.1.208 the phone asked for its high priority when a read started and for the power-saving one 60 s after it.
 * The high priority took effect first and the watch's own short request came 0.2 s behind it.
 */
class TransferLinkSpeed internal constructor(
    private val gatt: () -> LinkGatt,
    private val log: (String) -> Unit = { ConnectionKeepAlive.log(it) },
) {
    /** One line with the interval and latency the phone last reported, e.g. "Link at the LifeLog read: 390 ms, latency 4". */
    fun note(what: String) {
        val now = gatt().connectionIntervalMs()
        val latency = gatt().connectionLatency()
        log("Link at the $what: " + text(now) + if (latency == null) "" else ", latency $latency")
    }

    private fun text(ms: Double?): String = if (ms == null) "interval unknown" else "%.0f ms".format(ms)

    companion object {
        /** At or below this the link counts as short: the watch's own short interval is 30 ms, the phone's "balanced" up to 50 ms. */
        const val SHORT_MS = 50.0
    }
}
