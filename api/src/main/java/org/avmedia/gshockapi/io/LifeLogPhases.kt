package org.avmedia.gshockapi.io

import java.util.Locale

/**
 * Where the time of one LifeLog attempt went, for one log line. Pure: every mark takes the time it happened.
 *
 * The phases, in the order of the exchange: `wait` (asked until the job got the link, the first attempt only), `setup`
 * (the reads before START, and a workout read when one ran), `ready` (START until the watch reported ready, with the
 * polls sent), `handshake` (ready until the second START), `data` (until the watch's END, with the data packets and the
 * confirmed blocks) and `end` (the END echo and the hand-over). A phase the attempt did not reach is left out.
 */
class LifeLogPhases(private val askedMs: Long, private val startedMs: Long) {
    private var setupDoneMs: Long? = null
    private var readyMs: Long? = null
    private var dataStartMs: Long? = null
    private var endMs: Long? = null
    private var polls = 0
    private var packets = 0
    private var blocks = 0

    /** The reads before START are done; START goes out now. */
    fun setupDone(now: Long) { if (setupDoneMs == null) setupDoneMs = now }

    fun pollSent() { polls++ }

    /** The watch answered a poll ready. */
    fun ready(now: Long) { if (readyMs == null) readyMs = now }

    /** The handshake is done: the second START goes out. */
    fun dataStarts(now: Long) { if (dataStartMs == null) dataStartMs = now }

    fun packet() { packets++ }

    fun blockConfirmed() { blocks++ }

    /** The watch's END came. */
    fun ended(now: Long) { if (endMs == null) endMs = now }

    /**
     * The line, [finishedMs] being when the attempt was over and [outcome] how ("done", "stalled", ...). [linkBefore] and
     * [linkAfter]: the connection interval at the start and at the end, null when the phone reported none.
     */
    fun line(finishedMs: Long, outcome: String, linkBefore: Double? = null, linkAfter: Double? = null, locale: Locale = Locale.getDefault()): String {
        fun s(from: Long, to: Long) = String.format(locale, "%.1f s", (to - from).coerceAtLeast(0L) / 1000.0)
        val parts = mutableListOf<String>()
        if (startedMs - askedMs >= SHOWN_WAIT_MS) parts += "wait ${s(askedMs, startedMs)}"
        val setup = setupDoneMs
        parts += "setup ${s(startedMs, setup ?: finishedMs)}"
        if (setup != null) {
            val ready = readyMs
            parts += "ready ${s(setup, ready ?: finishedMs)} ($polls ${if (polls == 1) "poll" else "polls"})"
            if (ready != null) {
                val data = dataStartMs
                parts += "handshake ${s(ready, data ?: finishedMs)}"
                if (data != null) {
                    val end = endMs
                    parts += "data ${s(data, end ?: finishedMs)} ($packets ${if (packets == 1) "packet" else "packets"}, $blocks ${if (blocks == 1) "block" else "blocks"})"
                    if (end != null) parts += "end ${s(end, finishedMs)}"
                }
            }
        }
        val link = if (linkBefore == null && linkAfter == null) "" else "; link ${ms(linkBefore, locale)} to ${ms(linkAfter, locale)}"
        return "LifeLog phases ($outcome): " + parts.joinToString(", ") + link
    }

    private fun ms(v: Double?, locale: Locale) = if (v == null) "unknown" else String.format(locale, "%.0f ms", v)

    companion object {
        /** A shorter wait for the link is not worth a part of the line. */
        private const val SHOWN_WAIT_MS = 100L
    }
}
