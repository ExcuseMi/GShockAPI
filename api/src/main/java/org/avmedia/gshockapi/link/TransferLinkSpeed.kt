package org.avmedia.gshockapi.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.avmedia.gshockapi.casio.ConnectionKeepAlive

/**
 * The short connection interval for the time of a transfer on one link.
 *
 * Field logs of a GBX-H5600: between transfers the link runs at about 390 ms per connection event, and a LifeLog read is
 * some 35 round trips of one small frame each, so a read with almost no data took 30 s. The watch changes to its own
 * short interval (30 ms) only about 12 s after the read's handshake asked it to. A read that started on a link that was
 * still short took 5 s. So the phone asks for the short interval itself when a transfer starts.
 *
 * The way back: the watch asks for its long interval again by itself, as it did before this existed. Only when the link
 * is still short [releaseAfterMs] after the last transfer does the phone ask for the power-saving interval, so a watch
 * that did not ask is not kept awake. Every step is a request: a watch that refuses stays where it was, and nothing here
 * waits for an answer or holds a write back.
 */
class TransferLinkSpeed internal constructor(
    private val gatt: () -> LinkGatt,
    private val scope: CoroutineScope,
    private val busy: () -> Boolean = { false },
    private val log: (String) -> Unit = { ConnectionKeepAlive.log(it) },
) {
    /** How long after the last transfer the link may stay short before the phone asks for the power-saving interval. */
    @Volatile internal var releaseAfterMs = 60_000L

    private val lock = Any()
    private var holders = 0
    private var asked = false
    private var generation = 0L

    /** A transfer starts: the short interval is asked for. */
    fun begin(what: String) {
        synchronized(lock) {
            holders++
            generation++
        }
        ask(what)
    }

    /**
     * Asks for the short interval now, also when the link reports it already: the watch goes back to its long interval
     * by itself seconds after a transfer (field log 0.1.205: 30 ms at the check, 390 ms 1 s later, so a skipped ask cost
     * the whole read). Called at [begin] and again when the transfer really starts, after any wait for the link.
     */
    fun ask(what: String) {
        val now = gatt().connectionIntervalMs()
        val latency = gatt().connectionLatency()
        val ok = gatt().requestConnectionSpeed(fast = true)
        if (ok) synchronized(lock) { asked = true }
        val state = text(now) + if (latency == null) "" else ", latency $latency"
        log(
            if (ok) "Link: short interval asked for the $what (now $state)"
            else "Link: the short interval could not be asked for the $what (now $state)",
        )
    }

    /** The transfer ended. The check of the way back runs [releaseAfterMs] after the last one. */
    fun end() {
        val check = synchronized(lock) {
            if (holders > 0) holders--
            if (holders == 0 && asked) ++generation else null
        } ?: return
        scope.launch {
            repeat(MAX_CHECKS) {
                delay(releaseAfterMs)
                if (!synchronized(lock) { generation == check && holders == 0 && asked }) return@launch
                // A workout read that followed still runs: it sets the interval itself; look again later.
                if (!busy()) {
                    release()
                    return@launch
                }
            }
        }
    }

    private fun release() {
        synchronized(lock) { asked = false }
        val now = gatt().connectionIntervalMs()
        when {
            // No report at all on this connection: the request changed nothing, so there is nothing to take back.
            now == null -> log("Link: no interval reported after the transfer, nothing asked")
            now > SHORT_MS -> log("Link: back at ${text(now)} after the transfer, nothing asked")
            else -> {
                val ok = gatt().requestConnectionSpeed(fast = false)
                log("Link: still at ${text(now)} ${releaseAfterMs / 1000} s after the transfer, power-saving interval ${if (ok) "asked" else "could not be asked"}")
            }
        }
    }

    /** The link dropped: the next connection starts with its own interval, nothing is taken back on it. */
    fun onLinkLost() {
        synchronized(lock) {
            asked = false
            generation++
        }
    }

    private fun text(ms: Double?): String = if (ms == null) "interval unknown" else "%.0f ms".format(ms)

    companion object {
        /** At or below this the link counts as short: the watch's own short interval is 30 ms, the phone's "balanced" up to 50 ms. */
        const val SHORT_MS = 50.0

        /** How often the way back is looked at while another transfer still runs. */
        private const val MAX_CHECKS = 10
    }
}
