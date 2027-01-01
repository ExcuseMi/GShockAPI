package org.avmedia.gshockapi.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.avmedia.gshockapi.casio.ConnectionKeepAlive

/**
 * The work that runs on one link (a time sync, settings reads and writes, a health read), counted as stretches: the
 * first holder starts one, the last one lets go and, [graceMs] later with no new holder, it ends. Work that is large or
 * must not wait (the connection setup, a time sync, a health read, a workout read) asks the phone for its high
 * priority, the short connection interval, at once, and so do the reads inside it. A light holder by itself (one
 * settings read) asks nothing: from the watch's idle interval the switch takes longer than a few reads do, and the
 * link then stays short long after them. Only a long row of them (more than [LIGHT_ROW] in one stretch, a series such
 * as settings put back) asks, writes counted; a page a person opened asks at its second read ([personLooks],
 * [PAGE_ROW]). Work timed by the clock (a wake-up that rings) keeps the short interval with [keep]. Back asks nothing: a power-saving
 * ask (120 ms, latency 7 on Samsung) makes the next short ask wait about 6 s, and the watch goes back to its own
 * interval by itself. Never high while idle.
 *
 * Each held stretch is one sync: its reads, the reads that needed no request of their own (another reader's answer) and
 * its writes are counted, and at its end one line goes to the log and to [SyncReport.burstSink].
 */
class LinkSpeedHold internal constructor(
    private val gatt: () -> LinkGatt,
    private val scope: CoroutineScope,
    private val watch: () -> String = { "" },
    private val graceMs: Long = GRACE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { ConnectionKeepAlive.log(it) },
    /** Hears each stretch as it ends, with the names of all the work held in it (the link's idle shape ask). */
    private val onLetGo: (Burst, Set<String>) -> Unit = { _, _ -> },
    /** The shortest time between two asks for the short interval within one stretch. */
    private val reaskMs: Long = REASK_MS,
) {
    /**
     * True when the light work that starts now is a page's a person opened and waits for (set by the app): its row
     * asks after [PAGE_ROW] and not [LIGHT_ROW]. Asked in the coroutine of the read itself.
     */
    @Volatile var personLooks: () -> Boolean = { false }

    /** One held stretch, as it ended. [durationMs]: from the first hold to the last release (the grace left out). */
    data class Burst(
        val watch: String,
        val what: String,
        val startedMs: Long,
        val durationMs: Long,
        val reads: Int,
        val saved: Int,
        val writes: Int,
        val intervalMs: Double?,
        /** Reads whose request went out but got no answer (the link ended under them, a refusal, no answer in time). */
        val failed: Int = 0,
    ) {
        /** "settings read: 9 reads (4 more answered without a request), 1 writes in 1.3 s; link 15 ms"; "0 reads (1 failed)" */
        fun summary(): String {
            val saving = listOfNotNull("$failed failed".takeIf { failed > 0 }, "$saved more answered without a request".takeIf { saved > 0 })
                .takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()
            val link = if (intervalMs == null) "interval unknown" else String.format(java.util.Locale.US, "%.0f ms", intervalMs)
            return String.format(java.util.Locale.US, "%s: %d reads%s, %d writes in %.1f s; link %s", what, reads, saving, writes, durationMs / 1000.0, link)
        }

        fun text(): String = "Link sync ($what): " + summary().removePrefix("$what: ")
    }

    private var holders = 0
    private var releaser: Job? = null
    private var high = false
    private var askedAt = 0L

    /**
     * Whether this stretch asked for the short interval; the holders now that are not light; and the light holders in a
     * row with none of those ([LIGHT_ROW]).
     */
    private var asked = false
    private var heavy = 0
    private var lightRow = 0

    /** The stretch that runs: counts, start, last release, what started it. */
    private var what = ""
    private var startedMs = 0L
    private var lastReleaseMs = 0L
    private var reads = 0
    private var saved = 0
    private var writes = 0
    private var failed = 0
    private val works = mutableSetOf<String>()

    /** The log's own split of a stretch ([CONNECTION_SETUP]): the part after the setup, its start and the counts at it. */
    private var logWhat: String? = null
    private var logStartedMs = 0L
    private var logBase = IntArray(4)

    /** Counts the held stretches: an answer kept during one is good for the rest of it ([sameStretch]). */
    @Volatile var stretch: Long = 0L
        private set

    /** The last stretch that ended, null before the first. */
    @Volatile var last: Burst? = null
        private set

    /** True while a holder runs or the grace after the last one has not passed. */
    val held: Boolean get() = synchronized(this) { high }

    /** True while the stretch numbered [n] still runs. */
    fun sameStretch(n: Long): Boolean = synchronized(this) { high && stretch == n }

    /**
     * Runs [block] as work of the stretch; [what] names it in the log. It asks for the short interval at once, unless
     * [light] (one settings read): that one asks only as one of a long row ([LIGHT_ROW]).
     */
    suspend fun <T> hold(what: String, light: Boolean = false, block: suspend () -> T): T {
        acquire(what, light)
        try {
            return block()
        } finally {
            release(light)
        }
    }

    fun acquire(what: String, light: Boolean = false) {
        val ask: Boolean
        val row: Int
        var setupPart: Burst? = null
        val limit = when {
            !light -> LIGHT_ROW
            everyReadAsks -> 0
            runCatching { personLooks() }.getOrDefault(false) -> PAGE_ROW
            else -> LIGHT_ROW
        }
        synchronized(this) {
            // Other work in the grace after the connection setup's own hold: the setup's line ends here, so it counts only
            // its own steps (field emu477: page reads that came after it made "connection setup: 4 reads in 22.9 s").
            // Logging only: the stretch goes on as one (its answers, its number, its end and idle shape), and the link
            // stays short with no new ask; the rest of it is logged as its own line at its end.
            if (high && holders == 0 && logWhat == null && this.what == CONNECTION_SETUP && what != CONNECTION_SETUP) {
                setupPart = Burst(watch(), this.what, startedMs, (lastReleaseMs - startedMs).coerceAtLeast(0L), reads, saved, writes, gatt().connectionIntervalMs(), failed)
                logWhat = what
                logStartedMs = clock()
                logBase = intArrayOf(reads, saved, writes, failed)
            }
            holders++
            if (!high) works.clear()
            works += what
            releaser?.cancel()
            releaser = null
            if (!high) {
                high = true
                stretch++
                this.what = what
                startedMs = clock()
                reads = 0; saved = 0; writes = 0; failed = 0
                logWhat = null
                asked = false
                lightRow = 0
            }
            // A read inside other work (the connection setup's, a time sync's) is part of it and asks as that work does.
            // Light work after it (the reads after a health read) starts its own row.
            if (!light) { heavy++; lightRow = 0 } else if (heavy == 0) lightRow++
            row = lightRow
            ask = when {
                light && heavy == 0 && lightRow <= limit -> false
                !asked -> true
                // The watch may have gone back by itself meanwhile (it does about 6 s after a connection): asked again, not
                // more often than every [REASK_MS].
                else -> gatt().connectionIntervalMs().let { it != null && it > TransferLinkSpeed.SHORT_MS } && clock() - askedAt >= reaskMs
            }
            if (ask) { asked = true; askedAt = clock() }
        }
        setupPart?.let { report(it) }
        if (ask) {
            val now = gatt().connectionIntervalMs()
            val ok = gatt().requestConnectionSpeed(fast = true)
            val name = if (row > 0) "$what, $row in a row" else what
            log((if (ok) "Link: short interval asked for the $name" else "Link: the short interval could not be asked for the $name") + " (now ${text(now)})")
        }
    }

    fun release(light: Boolean = false) {
        synchronized(this) {
            if (holders == 0) return
            holders--
            if (!light) { heavy = (heavy - 1).coerceAtLeast(0); lightRow = 0 }
            lastReleaseMs = clock()
            if (holders > 0) return
            releaser = scope.launch {
                delay(graceMs)
                letGo()
            }
        }
    }

    /** One settings read sent during the stretch. */
    fun onRead() = synchronized(this) { if (high) reads++ }

    /** One settings read answered without a request of its own (it joined the same request, or a fresh answer). */
    fun onSaved() = synchronized(this) { if (high) saved++ }

    /** A read counted by [onRead] that got no answer (the link ended under it, a refusal, no answer in time): failed, not a read. */
    fun onReadFailed() = synchronized(this) { if (high && reads > 0) { reads--; failed++ } }

    /** One write during the stretch: in a row of light work it counts as one of the row (a series of settings written), and the next read asks. */
    fun onWrite() = synchronized(this) { if (high) { writes++; if (heavy == 0) lightRow++ } }

    /**
     * Keeps the short interval for work that goes by the clock and not by reads (a wake-up that rings: each call and
     * its delete must be heard at once): asked for now, and again every [REASK_MS] while the link is long (the watch
     * goes back by itself), until the handle is closed or [maxMs] passed ([KEEP_MAX_MS] at most), whichever comes
     * first. Closing twice, or after the time, does nothing. From the watch's idle interval the switch takes up to
     * 7 s: call it that long before the first moment that counts.
     */
    fun keep(what: String, maxMs: Long): AutoCloseable {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        var watcher: Job? = null
        fun close(why: String?) {
            if (!done.compareAndSet(false, true)) return
            if (why != null) log("Link: the short interval is not kept for the $what any more ($why)")
            release()
            watcher?.cancel()
        }
        acquire(what)
        val until = clock() + maxMs.coerceIn(0L, KEEP_MAX_MS)
        watcher = scope.launch {
            while (clock() < until) {
                delay(minOf(reaskMs, until - clock()).coerceAtLeast(1L))
                if (!done.get()) askAgain(what)
            }
            close("its longest time of ${maxMs.coerceIn(0L, KEEP_MAX_MS) / 1000} s passed")
        }
        return AutoCloseable { close(null) }
    }

    /** The link is long while [what] keeps it short: asked again, not more often than every [REASK_MS]. */
    private fun askAgain(what: String) {
        val now = gatt().connectionIntervalMs()
        synchronized(this) {
            if (now == null || now <= TransferLinkSpeed.SHORT_MS || clock() - askedAt < reaskMs) return
            asked = true
            askedAt = clock()
        }
        val ok = gatt().requestConnectionSpeed(fast = true)
        log((if (ok) "Link: short interval asked again for the $what" else "Link: the short interval could not be asked again for the $what") + " (now ${text(now)})")
    }

    /**
     * A new link (its GATT is ready): a stretch of the last link ends here, logged but with no idle shape ask, and the
     * next [acquire] starts this link's own stretch. Work of the last link that still runs (a read or a time sync that
     * waited across the drop and goes on on this link) keeps its hold: it is carried into the new stretch and its
     * release counts there. Field 0.1.487: such reads held the last link's stretch, the new link's setup joined it and
     * the line said "connection setup: 0 reads in 73.0 s".
     */
    fun newLink() {
        var ended: Burst? = null
        synchronized(this) {
            releaser?.cancel()
            releaser = null
            if (high) {
                high = false
                val end = if (holders == 0 && lastReleaseMs >= startedMs) lastReleaseMs else clock()
                val burst = Burst(watch(), what, startedMs, (end - startedMs).coerceAtLeast(0L), reads, saved, writes, gatt().connectionIntervalMs(), failed)
                last = burst
                ended = logWhat?.let { w ->
                    Burst(burst.watch, w, logStartedMs, (end - logStartedMs).coerceAtLeast(0L), reads - logBase[0], saved - logBase[1],
                        writes - logBase[2], burst.intervalMs, failed - logBase[3])
                } ?: burst
                logWhat = null
            }
        }
        ended?.let {
            log("Link: the ${it.what} of the last link ends with it, at the new link")
            report(it)
        }
    }

    private fun letGo() {
        val burst: Burst
        val logged: Burst
        val worked: Set<String>
        val wasAsked: Boolean
        synchronized(this) {
            if (holders > 0 || !high) return
            high = false
            releaser = null
            burst = Burst(watch(), what, startedMs, (lastReleaseMs - startedMs).coerceAtLeast(0L), reads, saved, writes, gatt().connectionIntervalMs(), failed)
            last = burst
            logged = logWhat?.let { w ->
                Burst(burst.watch, w, logStartedMs, (lastReleaseMs - logStartedMs).coerceAtLeast(0L), reads - logBase[0], saved - logBase[1],
                    writes - logBase[2], burst.intervalMs, failed - logBase[3])
            } ?: burst
            logWhat = null
            worked = works.toSet()
            wasAsked = asked
        }
        // No power-saving ask: on Samsung it gives 120 ms, latency 7, and the next short ask from there waits about 6 s
        // (6 events the watch is sure to hear) where the watch's own fast rhythm answers it in 0.2 s. The watch goes
        // back to its own interval by itself.
        log("Link: the watch keeps its own interval after the $what (now ${text(burst.intervalMs)}), nothing asked" + if (wasAsked) "" else ", nor the short interval before")
        report(logged)
        runCatching { onLetGo(burst, worked) }.onFailure { log("Link: the end of the $what could not be handled: ${it.message}") }
    }

    /** One stretch's line: the app words it in its own log when it hears it; the library's log has it otherwise. */
    private fun report(burst: Burst) {
        if (org.avmedia.gshockapi.log.SyncReport.burstSink == null) log(burst.text())
        org.avmedia.gshockapi.log.SyncReport.burst(burst)
    }

    private fun text(ms: Double?): String {
        if (ms == null) return "interval unknown"
        val latency = gatt().connectionLatency()
        return String.format(java.util.Locale.US, "%.0f ms", ms) + if (latency == null) "" else ", latency $latency"
    }

    companion object {
        /** How long the link stays short after the last holder, so back-to-back work does not flap it. */
        const val GRACE_MS = 2_000L

        /**
         * Light holders in a row in one stretch that ask nothing; the next one asks. From the watch's idle interval the
         * switch takes 6 of the events it is sure to hear (7 s at 390 ms, latency 2; 12 s at latency 4), about 9 reads,
         * so an ask pays only for a row far longer than that. Field 0.1.520, one day: 197 stretches of settings reads,
         * none over 19 in a row (a page's 11, the 13 to 15 after a health read); in 118 of 167 the switch came after
         * the last read, and the link then stayed short a median 33 s for nothing.
         */
        const val LIGHT_ROW = 20

        /**
         * The same for a page a person opened ([personLooks]): its second read asks. The first never does: one read
         * back after a tap is over before a switch. The switch comes 6 events after the ask: about 2 s on an idle
         * link of 300 ms, latency 0, and 7 s on the watch's own 390 ms, latency 2, where a page's row of 11 ends at
         * about the same time as without the ask.
         */
        const val PAGE_ROW = 1

        /** The longest [keep]. */
        const val KEEP_MAX_MS = 30 * 60_000L

        /**
         * Every settings read asks for the short interval at once, as until 0.1.525: a switch to tell a fault of the
         * watch from the slower reads, set by the app (Remote help on testing builds). All links of the process.
         */
        @Volatile var everyReadAsks: Boolean = false

        /** The shortest time between two asks for the short interval within one stretch. */
        const val REASK_MS = 3_000L

        /** The name the connection setup holds the link under: its line counts only its own part of the stretch. */
        const val CONNECTION_SETUP = "connection setup"

        /** The name a LifeLog read holds the link under: its own end asks the idle shape. */
        const val LIFELOG_READ = "LifeLog read"
    }
}
