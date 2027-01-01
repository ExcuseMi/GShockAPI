package org.avmedia.gshockapi.casio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.link.JobOutcome
import timber.log.Timber

/** The notification texts of one link: what its watch allows and one text at a time to it. Made only by its link. */
class LinkNotifications internal constructor(link: org.avmedia.gshockapi.link.WatchLink, busy: () -> Boolean) {
    val gate: LinkNotificationGate = LinkNotificationGate()

    val sender: LinkNotificationSender = LinkNotificationSender(link, gate, busy)

    /** Called when this link ended: what was sent on it is no longer on the watch. */
    @Volatile var onLinkEnded: (() -> Unit)? = null

    /** Called when the connection setup of this link is over: its start command (`3D 01`) comes now, on some kinds of link never. */
    @Volatile var onSetupOver: (() -> Unit)? = null

    /**
     * The link ended. The GBX-H5600 keeps its notification list only while the link lasts (its own app sends the
     * current notifications again after every new link), so the count of what this link carried is said once here.
     */
    fun linkEnded() {
        gate.linkEnded()
        val n = sender.takeSentCount()
        runCatching { onLinkEnded?.invoke() }
        ConnectionKeepAlive.log("link ended, $n notification${if (n == 1) " was" else "s were"} sent since the last link" + if (n > 0) " (the watch's list is empty after a new link until they are sent again)" else "")
    }
}

/**
 * What one watch said about notification texts: the last command of the notification manager (`0x3D`, from the watch) and the
 * MTU it reports in the watch condition (`0x28`, value index 4 and 5, low byte first).
 */
class LinkNotificationGate internal constructor() {
    companion object {

        /** Commands that stop the app from sending: pause (data transfer, setting operation, activity) and stop (switched off). */
        private val STOPPED = setOf(0x10, 0x11, 0x12, 0x20)

        /** Commands that start it: by the user, woke up, receiving again. */
        private val STARTED = setOf(0x00, 0x01, 0x02)

        /** Each command in words, for the log. */
        private val SAYS = mapOf(
            0x00 to "starts them: switched on", 0x01 to "starts them: it woke up", 0x02 to "starts them again after a pause",
            0x10 to "pauses them for a data transfer: every text and call waits", 0x11 to "pauses them for a setting: every text and call waits",
            0x12 to "pauses them for an activity: every text and call waits", 0x20 to "stops them: every text and call waits",
        )
    }

    @Volatile private var command = -1

    /**
     * Called with each start command of the watch (`3D 00`, `01`, `02`: by the user, woke up, receiving again). The
     * watch's own app sends its current notifications at each of them; the watch's list is empty after a new link.
     */
    @Volatile var onStart: ((Int) -> Unit)? = null

    @Volatile var mtu = 0
        private set

    fun reset() {
        command = -1
        mtu = 0
    }

    /** The link ended: a pause the watch said on it does not hold for the next one (before the first command sending is allowed). */
    fun linkEnded() {
        command = -1
    }

    /** An unasked `3D command ...` from the watch. The value of our own read (`3D 30 ...`) is not a command and is ignored. */
    fun onManager(data: String) {
        val b = parseNotificationHex(data)
        val value = (b.getOrNull(1)?.toInt() ?: return) and 0xFF
        if (value in STARTED || value in STOPPED) {
            if (value != command) ConnectionKeepAlive.log("notifications: the watch ${SAYS[value]} (3D %02X)".format(value))
            command = value
        }
        if (value in STARTED) runCatching { onStart?.invoke(value) }
    }

    /** The `0x28` answer: the MTU is the 16 bit value at value index 4 and 5. */
    fun onCondition(data: String) {
        val b = parseNotificationHex(data)
        if (b.size < 7 || b[0] != 0x28.toByte()) return
        val value = (b[5].toInt() and 0xFF) or ((b[6].toInt() and 0xFF) shl 8)
        if (value in 23..517) mtu = value
    }

    /** False after a pause or stop command; before the first command the watch has said nothing and sending is allowed. */
    fun allowed(): Boolean = command !in STOPPED

    /** The bytes per chunk: the MTU minus 4, and 20 until the watch condition was read. */
    fun chunkSize(): Int = if (mtu > 0) mtu - 4 else 20
}

/**
 * Sends a notification text to the watch of one link the way it accepts it: on the notification characteristic, without response, in chunks of
 * the MTU minus 4 bytes, the next chunk [spacingMs] after the write result of the one before, a failed write drops the rest, and
 * only while the watch allows it and no LifeLog or workout transfer runs (then the text is held back and sent after it; a
 * call that rings goes between two frames of it, see [send]). One text at a time. A link that drops between two chunks: the whole text is sent once more on the next link, never only its rest
 * (the watch showed the second half of a text alone); a second drop drops the text.
 */
class LinkNotificationSender internal constructor(
    link: org.avmedia.gshockapi.link.WatchLink,
    private val gate: LinkNotificationGate,
    /** True while a transfer holds the link; the default asks this link's transfers. */
    @Volatile var busy: () -> Boolean,
) {
    /** 2000 ms for the DW-H5600 family, 500 ms for other models. */
    @Volatile var spacingMs = LongProcess.NOTIFICATION_TEXTS.chunkGapMs ?: 2_000L

    /** One write on the notification characteristic of this link; true when its write result came. */
    @Volatile var writer: suspend (ByteArray) -> Boolean = { chunk -> write(link, chunk, org.avmedia.gshockapi.link.OnDisconnect.WAIT, more = false) }

    /**
     * A chunk after the first: it ends with the link instead of waiting for the next one (it waited up to 3 minutes and
     * went out there alone), also when it is asked while the link is down. A test that puts its own [writer] in gets that one for every chunk.
     */
    private val linkWriter = writer
    private val laterWriter: suspend (ByteArray, Boolean) -> Boolean = { chunk, more -> write(link, chunk, org.avmedia.gshockapi.link.OnDisconnect.CANCEL, more) }

    /**
     * The quiet a health or workout read waits for after a chunk; with [more] to come it does not begin before the next
     * one. It began in the 2 s between two chunks, and the rest, the mark and every new text waited 20 s and more for it.
     */
    private fun settle(more: Boolean): Long = org.avmedia.gshockapi.link.JobSpec.COMMAND_SETTLE_MS + if (more) spacingMs else 0L

    /** Whether a text is still wanted; [begun] is told right before its first write: from then on the watch may have it. */
    private class Wanted(private val still: () -> Boolean, val begun: () -> Unit = {}) {
        operator fun invoke(): Boolean = still()
    }

    /** A transfer waits for the watch's answer to its first request ([org.avmedia.gshockapi.link.WatchJobQueue.transferOpening]). */
    private val opening: () -> Boolean = { link.jobs.transferOpening() }

    /**
     * The first chunk of a text: it may wait for the next link, and is written only when the text is still [wanted] once
     * its turn comes. A text cancelled meanwhile (a phone call that ended) went out late on that link; it ends here with
     * a CancellationException, nothing written.
     */
    private val firstWriter: suspend (ByteArray, Wanted, Boolean, Boolean) -> Boolean? = { chunk, wanted, urgent, more ->
        val gone = { CancellationException("its sender stopped waiting") }
        // The link ended before its turn and this is the next one: its setup comes first.
        var early = false
        val out = link.command(GetSetMode.NOTIFY, chunk[0].toInt(), settleMs = settle(more)) {
            if (!wanted()) throw gone()
            if (!urgent && setupPending()) { early = true; error("the connection setup is not over") }
            wanted.begun()
            chunk
        }.await()
        when (out) {
            is JobOutcome.Done -> out.value.ok
            is JobOutcome.Failed -> {
                if (!wanted()) throw gone()
                if (early) null else false.also { ConnectionKeepAlive.log("notification chunk: ${out.detail}") }
            }
        }
    }

    /**
     * A ringing call's one write while a transfer holds the link: between two of its frames, as the watch's own app does it
     * (its ordinary texts wait for the transfer, a call does not). The transfer's own frames keep their order, and it confirms a
     * block or a workout only once it has it whole. Null: the link dropped first.
     */
    private val besideWriter: suspend (ByteArray, Wanted) -> Boolean? = { chunk, wanted ->
        val drops = linkDrops()
        val beside = link.jobs.besideTransfer(GetSetMode.NOTIFY, chunk) { wanted().also { if (it) wanted.begun() } }
        if (beside == null) firstWriter(chunk, wanted, true, false) else {
            val out = beside.await()
            when {
                out.ok -> true.also { ConnectionKeepAlive.log("notification text: a ringing call went out between two frames of the running transfer") }
                !wanted() -> throw CancellationException("its sender stopped waiting")
                linkDrops() != drops -> null
                else -> false
            }
        }
    }

    private suspend fun write(link: org.avmedia.gshockapi.link.WatchLink, chunk: ByteArray, rule: org.avmedia.gshockapi.link.OnDisconnect, more: Boolean): Boolean =
        when (val out = link.command(GetSetMode.NOTIFY, chunk, rule, settle(more), thisLinkOnly = rule == org.avmedia.gshockapi.link.OnDisconnect.CANCEL).await()) {
            is JobOutcome.Done -> out.value.ok
            is JobOutcome.Failed -> false.also { ConnectionKeepAlive.log("notification chunk: ${out.detail}") }
        }

    /** [frames] in one job of this link, so far apart, up to the first that fails: which went out. */
    private val atOnce: suspend (List<ByteArray>, Long) -> List<Boolean> = { frames, floorMs ->
        val oks = ArrayList<Boolean>()
        if (writer !== linkWriter) {
            for ((i, f) in frames.withIndex()) { if (i > 0) delay(floorMs); oks += writer(f); if (!oks.last()) break }
        } else {
            // Told when the last is written: the job keeps the link [floorMs] longer.
            val written = kotlinx.coroutines.CompletableDeferred<Unit>()
            val job = link.notify(frames, floorMs) { oks += it.ok; if (!it.ok || oks.size == frames.size) written.complete(Unit) }
            job.invokeOnCompletion { written.complete(Unit) }
            written.await()
            (if (oks.size < frames.size) job.await() as? JobOutcome.Failed else null)?.let { ConnectionKeepAlive.log("notification chunk: ${it.detail}") }
        }
        // A job that ended early (the link dropped) leaves the frame it was at as failed.
        if (oks.size < frames.size && oks.lastOrNull() != false) oks + false else oks
    }

    /**
     * Whether an ordinary text must still wait for this link's connection setup. An H5600 only: until its setup is over
     * ([ConnectionSetup.isOver]), at most [setupLimitMs] after the link came (a setup that waits for a busy watch on a link
     * the phone made has no end of its own). True too while there is no link: it goes out after the next one's setup.
     */
    @Volatile var setupPending: () -> Boolean = {
        link.watchInfo.info.protocol === org.avmedia.gshockapi.protocols.H5600Protocol && !link.connection.setup.isOver() &&
            !(link.state.value == org.avmedia.gshockapi.link.LinkState.READY && link.connection.setup.sinceLinkMs() >= setupLimitMs)
    }

    /** Whether an ordinary text would wait now: for the setup ([setupPending]), a pause of the watch or a transfer. */
    fun waits(): Boolean = setupPending() || !gate.allowed() || busy()

    /** The longest an ordinary text waits for the setup of a link that is up, counted from that link's start. */
    @Volatile var setupLimitMs = SETUP_LIMIT_MS

    /** The longest it waits in all, links that end meanwhile included: as long as a write waits for a link. */
    @Volatile var linkWaitMs = org.avmedia.gshockapi.link.JobSpec.COMMAND_DEADLINE_MS

    /** ", 1234 ms after the link came" for the log of the frames. */
    private val sinceLink: () -> Long = { link.connection.setup.sinceLinkMs() }

    /** How often the link dropped so far ([org.avmedia.gshockapi.link.WatchLink.drops]); a test seam. */
    @Volatile var linkDrops: () -> Int = { link.drops }

    @Volatile var holdLimitMs = 10 * 60_000L

    @Volatile var holdPollMs = 500L

    private val sentCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** How many texts went out since the last call (the link's count, taken when it ends). */
    fun takeSentCount(): Int = sentCount.getAndSet(0)

    /** The line of ordinary texts; a [turn] holds it for all of its texts. */
    private val mutex = Mutex()

    /** The line of urgent texts ([send]): it waits for no turn and no ordinary text in line. */
    private val urgentLine = Mutex()

    /** Held while one text (or one unit) is written, whichever line it came from: no text goes out inside another. */
    private val air = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun chunks(buffer: ByteArray, size: Int): List<ByteArray> =
        if (size <= 0) emptyList() else buffer.toList().chunked(size).map { it.toByteArray() }

    /**
     * Queues [buffer] (already inverted). The result comes when the text is sent, dropped or held back too long; each
     * outcome is one line in the watch log (a text that never reached the watch was silent before).
     *
     * The text takes its place in the line before this returns (it runs in the caller up to its first wait), so texts
     * go out in the order they were handed over: each started on a thread of its own before, and two could swap.
     *
     * Cancelling the result while the text still waits (its turn, the watch's allowance, the link) drops it: it is never
     * written, also not on a later link. Once its first chunk is written it goes out whole on that link; when the link
     * drops before its end, a cancelled text is not sent once more.
     */
    fun send(buffer: ByteArray): Deferred<NotificationSender.Outcome> = send(buffer, urgent = false)

    /**
     * [send]; [urgent]: ahead of every ordinary text that waits, and between two texts of a [turn] (a call, a wake-up
     * buzz, their delete), and without a wait for the connection setup ([setupPending]). Urgent ones keep their own order. Only a text already being written is waited for.
     */
    fun send(buffer: ByteArray, urgent: Boolean): Deferred<NotificationSender.Outcome> = send(buffer, urgent, ringing = false)

    /**
     * [send]; [ringing]: an urgent text of a call that rings now, or its delete. It does not wait for the end of a LifeLog
     * or workout transfer, when it is one write (two would stand 2 s apart in it), only for the watch's answer to the
     * transfer's first request, [OPENING_HOLD_MS] at most. A pause the watch says holds it as any. [begun] is told right
     * before its first write; not [needed] any more at its turn in the line: nothing is sent (EMPTY).
     */
    internal fun send(buffer: ByteArray, urgent: Boolean, ringing: Boolean, begun: () -> Unit = {}, needed: () -> Boolean = { true }): Deferred<NotificationSender.Outcome> =
        scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val wanted = Wanted({ isActive }, begun)
            var heldSince = 0L
            val beside = {
                buffer.size <= gate.chunkSize() && (!opening() || System.nanoTime().let { now ->
                    if (heldSince == 0L) heldSince = now
                    now - heldSince >= OPENING_HOLD_MS * 1_000_000
                })
            }
            val outcome = try {
                (if (urgent) urgentLine else mutex).withLock {
                    if (!needed()) {
                        ConnectionKeepAlive.log("notification delete left out: its text never went out")
                        return@async NotificationSender.Outcome.EMPTY
                    }
                    sendOne(buffer, wanted, urgent, if (urgent && ringing) beside else null)
                }
            } catch (e: CancellationException) {
                logDropped(buffer)
                throw e
            }
            logOutcome(buffer, outcome)
            outcome
        }

    /**
     * Queues [buffers] (each already inverted) as one unit, such as a delete frame and the text that takes its place:
     * one wait for the watch's allowance, then each in order with nothing of another sender between them. A pause the
     * watch says after the first went out does not hold the rest (the first must not stay alone on the watch). The
     * first that is not SENT ends the unit; the ones after it are not sent and have no outcome. The texts after the
     * first are written on this link only: when it drops they are not sent on the next one. Cancelling the result while
     * the unit still waits drops all of it, as [send].
     */
    fun sendTogether(buffers: List<ByteArray>): Deferred<List<NotificationSender.Outcome>> =
        scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val outcomes = mutableListOf<NotificationSender.Outcome>()
            val wanted = Wanted({ isActive })
            try {
                mutex.withLock {
                    val first = sendOne(buffers.first(), wanted, urgent = false) {
                        outcomes += it
                        logOutcome(buffers.first(), it)
                        for (buffer in buffers.drop(1)) {
                            if (outcomes.last() != NotificationSender.Outcome.SENT) break
                            val outcome = writePieces(buffer, wanted, thisLinkOnly = true) ?: NotificationSender.Outcome.WRITE_FAILED
                            outcomes += outcome
                            logOutcome(buffer, outcome)
                        }
                    }
                    if (outcomes.isEmpty()) {
                        outcomes += first
                        logOutcome(buffers.first(), first)
                    }
                }
            } catch (e: CancellationException) {
                buffers.forEach(::logDropped)
                throw e
            }
            outcomes
        }

    /**
     * Runs [write] once the watch allows a text, the link's setup is over (not waited for when [urgent]) and no other
     * text is being written; null: not so within [holdLimitMs] or [linkWaitMs]. [beside]: a transfer does not hold it. Once begun it is not cancelled.
     */
    private suspend fun <T : Any> onAir(urgent: Boolean, beside: (() -> Boolean)? = null, write: suspend () -> T): T? {
        while ((urgent || awaitSetup()) && awaitAllowed(beside)) {
            air.withLock {
                // The watch may have paused, or its link ended, while the text before it was written.
                if (gate.allowed() && (!busy() || beside?.invoke() == true) && (urgent || !setupPending())) return withContext(NonCancellable) { write() }
            }
        }
        return null
    }

    /** Waits while [setupPending]; false after [linkWaitMs]. Nothing is held but the line: an urgent text goes past it. */
    private suspend fun awaitSetup(): Boolean {
        if (!setupPending()) return true
        val since = System.nanoTime()
        fun waited() = (System.nanoTime() - since) / 1_000_000
        while (setupPending()) {
            if (waited() >= linkWaitMs) return false
            delay(minOf(holdPollMs, SETUP_POLL_MS))
        }
        ConnectionKeepAlive.log("notification text waited ${waited()} ms for the connection setup" + if (sinceLink() >= setupLimitMs) " (its limit)" else "")
        return true
    }

    /** The line of this link held by [turn]: only its texts and urgent ones go out until the block ends. */
    inner class Turn internal constructor() {
        /**
         * Sends [buffers] (each already inverted) in order, with no pause of the watch between them; the first that is
         * not SENT ends them. Waits first until the watch allows a text. Written on this link only: when it drops
         * nothing of them goes out on the next one. The outcome of the last one that was tried.
         */
        suspend fun send(vararg buffers: ByteArray): NotificationSender.Outcome {
            return onAir(urgent = false) {
                var outcome = NotificationSender.Outcome.EMPTY
                for (buffer in buffers) {
                    outcome = writePieces(buffer, Wanted({ true }), thisLinkOnly = true) ?: NotificationSender.Outcome.WRITE_FAILED
                    logOutcome(buffer, outcome)
                    if (outcome != NotificationSender.Outcome.SENT) break
                }
                outcome
            } ?: NotificationSender.Outcome.HELD_TOO_LONG.also { logOutcome(buffers.first(), it) }
        }

        /**
         * [send] for [buffers] of one write each, [floorMs] apart, as one job of the link: no read or other write goes between
         * them, nor in the [floorMs] after the last, in which the next can be handed over. The outcome of each that was tried; the first that is not SENT ends them.
         */
        suspend fun sendAtOnce(buffers: List<ByteArray>, floorMs: Long): List<NotificationSender.Outcome> =
            onAir(urgent = false) {
                val oks = atOnce(buffers, floorMs)
                oks.mapIndexed { i, ok -> (if (ok) NotificationSender.Outcome.SENT else NotificationSender.Outcome.WRITE_FAILED).also { logOutcome(buffers[i], it) } }
            } ?: listOf(NotificationSender.Outcome.HELD_TOO_LONG.also { logOutcome(buffers.first(), it) })
    }

    /**
     * Runs [block] while it holds the line: the texts it sends with its [Turn] go out with nothing of another sender
     * between them but urgent ones, and an ordinary text handed over meanwhile ([send]) goes out after them. [block]
     * must not wait for an ordinary [send] or [sendTogether] itself, they wait for its end. Cancelling the caller ends it between two texts.
     */
    suspend fun <T> turn(block: suspend (Turn) -> T): T = mutex.withLock { block(Turn()) }

    /**
     * One text: a link that drops before its end sends it once more, whole, after the same waits as the first time.
     * [then] runs with its outcome before any other text can go out (not when it was never allowed).
     */
    private suspend fun sendOne(buffer: ByteArray, wanted: Wanted, urgent: Boolean, beside: (() -> Boolean)? = null, then: suspend (NotificationSender.Outcome) -> Unit = {}): NotificationSender.Outcome {
        for (last in listOf(false, true)) {
            var dropped = false
            val outcome = onAir(urgent, beside) {
                val sent = writePieces(buffer, wanted, urgent = urgent, beside = beside?.invoke() == true)
                dropped = sent == null
                (sent ?: NotificationSender.Outcome.WRITE_FAILED).also { if (!dropped || last) then(it) }
            } ?: return NotificationSender.Outcome.HELD_TOO_LONG
            if (!dropped) return outcome
            ConnectionKeepAlive.log("notification text: the link dropped " + if (last) "again between two chunks" else "between two chunks, the whole text is sent once more")
        }
        return NotificationSender.Outcome.WRITE_FAILED
    }

    private fun logOutcome(buffer: ByteArray, outcome: NotificationSender.Outcome) {
        if (outcome == NotificationSender.Outcome.SENT) sentCount.incrementAndGet()
        ConnectionKeepAlive.log(
            when (outcome) {
                NotificationSender.Outcome.SENT -> "notification text sent (${buffer.size} bytes): ${org.avmedia.gshockapi.io.AppNotificationIOFunctional.describe(buffer)}${frameLine(buffer)}"
                NotificationSender.Outcome.HELD_TOO_LONG -> "notification text dropped: the watch did not allow it for ${holdLimitMs / 1000} s, or no link had its setup done for ${linkWaitMs / 1000} s (${org.avmedia.gshockapi.io.AppNotificationIOFunctional.describe(buffer)})"
                NotificationSender.Outcome.WRITE_FAILED -> "notification text dropped: a chunk write failed (${org.avmedia.gshockapi.io.AppNotificationIOFunctional.describe(buffer)})${frameLine(buffer)}"
                NotificationSender.Outcome.EMPTY -> "notification text dropped: empty"
            },
        )
    }

    /** The frame itself without its words, its writes and its moment on the link; "" unless [NotificationFrameLog.on]. */
    private fun frameLine(buffer: ByteArray): String =
        if (!NotificationFrameLog.on) "" else "; frame ${org.avmedia.gshockapi.io.AppNotificationIOFunctional.withoutWords(buffer)}; " +
            "writes of ${chunks(buffer, gate.chunkSize()).joinToString(" + ") { it.size.toString() }} bytes, ended ${sinceLink()} ms after the link came"

    private fun logDropped(buffer: ByteArray) =
        ConnectionKeepAlive.log("notification text dropped: its sender stopped waiting before it went out (${org.avmedia.gshockapi.io.AppNotificationIOFunctional.describe(buffer)})")

    /** False when the watch did not allow a text within [holdLimitMs]: the text is dropped. */
    private suspend fun awaitAllowed(beside: (() -> Boolean)?): Boolean {
        var held = 0L
        val pollMs = if (beside != null) minOf(holdPollMs, RINGING_POLL_MS) else holdPollMs
        while (!gate.allowed() || busy() && beside?.invoke() != true) {
            if (held >= holdLimitMs) {
                Timber.w("Notification text dropped: the watch did not allow it for ${holdLimitMs / 1000} s")
                return false
            }
            delay(holdPollMs)
            held += holdPollMs
        }
        return true
    }

    /**
     * The text in chunks, [spacingMs] apart; a failed chunk drops the rest. Null: the link dropped after the first chunk
     * went out, so the rest was not sent (on the next link it would arrive without its start). [thisLinkOnly]: the first
     * chunk too ends with the link instead of waiting for the next one.
     */
    private suspend fun writePieces(buffer: ByteArray, wanted: Wanted, thisLinkOnly: Boolean = false, urgent: Boolean = false, beside: Boolean = false): NotificationSender.Outcome? {
        val pieces = chunks(buffer, gate.chunkSize())
        if (pieces.isEmpty()) return NotificationSender.Outcome.EMPTY
        var drops = 0
        for ((i, piece) in pieces.withIndex()) {
            if (i > 0 && linkDrops() != drops) return null
            val ok = when {
                writer !== linkWriter -> { wanted.begun(); writer(piece) }
                beside && pieces.size == 1 && busy() -> besideWriter(piece, wanted) ?: return null
                i > 0 || thisLinkOnly -> laterWriter(piece, i < pieces.lastIndex)
                else -> firstWriter(piece, wanted, urgent, i < pieces.lastIndex) ?: return null
            }
            // The first chunk may have waited for the link: the count is taken once it went out. A drop right after the
            // last chunk went out is no reason to send again: the watch has the whole text and would show it twice.
            val whole = ok && i == pieces.lastIndex
            if (i == 0) drops = linkDrops() else if (!whole && linkDrops() != drops) return null
            if (!ok) {
                Timber.w("Notification text: chunk ${i + 1} of ${pieces.size} failed, the rest is dropped")
                return NotificationSender.Outcome.WRITE_FAILED
            }
            if (i < pieces.size - 1) delay(spacingMs)
        }
        return NotificationSender.Outcome.SENT
    }

    companion object {
        /**
         * Longer than a setup takes: one held for a busy watch starts 20 s after the link came
         * ([ConnectionSetup.HELD_LIMIT_MS]) and ended 26 s later at most in the logs of a GBX-H5600.
         */
        const val SETUP_LIMIT_MS = 60_000L

        private const val SETUP_POLL_MS = 100L

        /** The longest a ringing call waits for a transfer's opening. */
        private const val OPENING_HOLD_MS = 1_900L

        /** A ringing call looks this often whether it may go. */
        private const val RINGING_POLL_MS = 100L
    }
}

/** The bytes of a notification as the protocol hands it on ("3D 10"). */
internal fun parseNotificationHex(hex: String): ByteArray =
    hex.trim().split(' ').filter { it.isNotBlank() }.mapNotNull { it.removePrefix("0x").toIntOrNull(16)?.toByte() }.toByteArray()
