package org.avmedia.gshockapi.io

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.ConnectionKeepAlive
import org.avmedia.gshockapi.casio.ConnectionSetup
import org.avmedia.gshockapi.link.JobOutcome
import org.avmedia.gshockapi.link.OnDisconnect
import org.avmedia.gshockapi.link.WatchLink
import org.avmedia.gshockapi.protocols.H5600Protocol

/** Whether, and how often, a watch's own idle timeout ([LinkIdleTimeout]) is put right. The owner of the links sets it. */
object IdleTimeoutRule {
    /** Whether the watch of the link with key `address` may be asked and written now. Default: never, as before. */
    @Volatile var allowed: (address: String) -> Boolean = { false }

    /** At most this many checks of one watch in [WINDOW_MS], whatever came of them. */
    const val MAX_TRIES = 3
    const val WINDOW_MS = 24 * 60 * 60_000L

    /** When each watch was checked ([WatchQuiet.now]). Here and not in the link: a watch let go and opened again has a new one. */
    private val tries = ConcurrentHashMap<String, List<Long>>()

    /** Takes one of the tries of [address] at [now]; false: none left. */
    internal fun take(address: String, now: Long = WatchQuiet.now()): Boolean {
        var taken = false
        tries.compute(address) { _, before ->
            val recent = before.orEmpty().filter { now - it < WINDOW_MS }
            taken = recent.size < MAX_TRIES
            if (taken) recent + now else recent
        }
        return taken
    }

    /** The try taken last was none: the watch was busy. */
    internal fun giveBack(address: String) {
        tries.computeIfPresent(address) { _, t -> t.dropLast(1) }
    }

    internal fun forget() = tries.clear()
}

/**
 * The supervision timeout an always-connected H5600 watch keeps for its own idle link (`0x3A`, value index 7 and 8, in
 * 10 ms units). The connection setup sets it to 15 s only on kinds 9 and 10; a watch reset to factory values holds 6 s
 * and then connects itself (kind 14), so it kept 6 s and short radio gaps ended the link. When the phone reports the
 * watch's own idle interval with a shorter timeout, `0x3A` is read once, written back with 15 s when it differs
 * ([ConnectionSetup.writeBackValue]) and read back. The watch uses it the next time it goes back to its idle interval.
 *
 * One check per link, [IdleTimeoutRule.MAX_TRIES] a day. It waits while the link is held for other work (the connection
 * setup included), a transfer runs, the watch is busy or the app holds it back, and is looked at again at the next
 * report and at the end of each held stretch.
 */
class LinkIdleTimeout internal constructor(private val link: WatchLink, private val scope: CoroutineScope) {
    private val lock = Any()
    private var seen = false
    private var checked = false
    private var job: Job? = null

    /** The phone reported this link's shape ([timeoutUnits] of 10 ms). */
    fun onReport(intervalMs: Double, latency: Int, timeoutUnits: Int) {
        if (short(intervalMs, latency, timeoutUnits)) synchronized(lock) { seen = true }
        check()
    }

    /** Starts the check when one is due and nothing is in its way. */
    fun check() {
        synchronized(lock) {
            if (!seen || checked || job?.isActive == true || blocked()) return
            if (!IdleTimeoutRule.take(link.key)) return
            checked = true
            job = scope.launch { if (!run()) { IdleTimeoutRule.giveBack(link.key); synchronized(lock) { checked = false } } }
        }
    }

    /** The link ended: what was started on it ends too, and the next link is looked at anew. */
    fun onLinkLost() {
        synchronized(lock) {
            job?.cancel()
            job = null
            seen = false
            checked = false
        }
    }

    /** The watch's own idle interval with a timeout under 15 s, and not the shape the app asked for. */
    private fun short(intervalMs: Double, latency: Int, timeoutUnits: Int): Boolean {
        val own = LinkIdleShape.DEFAULT
        if (timeoutUnits >= own.timeout || !own.matches(intervalMs, own.latency)) return false
        val asked = TransferEndLink.wanted() ?: return true
        return !(asked.timeout == timeoutUnits && asked.matches(intervalMs, latency))
    }

    private fun blocked(): Boolean {
        val info = link.watchInfo.info
        return info.protocol !== H5600Protocol || !info.alwaysConnected || !link.connection.setup.isOver() ||
            link.fast.held || link.transfers.busy || held()
    }

    private fun held(): Boolean =
        runCatching { WatchQuiet.setupHeld(link.key) }.getOrDefault(false) || !runCatching { IdleTimeoutRule.allowed(link.key) }.getOrDefault(false)

    /** False: the watch became busy before anything was written, so this was no check. */
    private suspend fun run(): Boolean = link.rawSettings.withLock(CODE) {
        val reply = link.rawSettings.read(byteArrayOf(CODE.toByte()), fresh = true)
        val before = reply.frame
        when {
            before == null && reply.failure == WatchQuiet.BUSY -> return@withLock false
            before == null -> return@withLock said("0x3A not read (${reply.failure}), nothing written")
            before.size != FRAME_BYTES -> return@withLock said("0x3A read ${hex(before)}, ${before.size} bytes and not $FRAME_BYTES, nothing written")
        }
        val after = ConnectionSetup.writeBackValue(CODE, before!!)
        if (after.contentEquals(before)) return@withLock said("0x3A read ${text(before)}, nothing to write")
        if (held()) return@withLock false
        // Never on a later link: a drop before it went out cancels it.
        val out = link.command(GetSetMode.SET, after, OnDisconnect.CANCEL, thisLinkOnly = true).await()
        val ok = out is JobOutcome.Done && out.value.ok
        val back = link.rawSettings.read(byteArrayOf(CODE.toByte()), fresh = true)
        said("0x3A read ${text(before)}, written ${text(after)}${if (ok) "" else " (not confirmed)"}, read back " + when {
            back.frame == null -> "nothing (${back.failure})"
            back.frame.contentEquals(after) -> "the same"
            else -> "${hex(back.frame)}, not kept"
        })
    }

    private fun said(what: String): Boolean {
        ConnectionKeepAlive.log("Link: the watch's own idle timeout: $what")
        return true
    }

    private fun text(frame: ByteArray): String {
        val units = (frame[8].toInt() and 0xFF) or ((frame[9].toInt() and 0xFF) shl 8)
        return hex(frame) + String.format(Locale.US, " (%.1f s)", units / 100.0).replace(".0 s", " s")
    }

    private fun hex(frame: ByteArray) = frame.joinToString(" ") { "%02X".format(it) }

    private companion object {
        const val CODE = 0x3A

        /** The code and its nine value bytes. */
        const val FRAME_BYTES = 10
    }
}
