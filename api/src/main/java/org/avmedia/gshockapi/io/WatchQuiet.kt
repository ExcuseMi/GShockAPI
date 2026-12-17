package org.avmedia.gshockapi.io

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * A watch in a measurement or exercise screen (its `0x28` has b8 bit 04 set, [WatchCondition.NO_CHANGE]) is left
 * alone: traffic on the link then disturbed its measurement (the watch showed ERROR during a breathing exercise's
 * preparation while the app read it). The link's owner says which watch is busy ([busy], by the link's key, its
 * address); while so, a settings read of any code but `0x28` is not sent ([LinkRawSettings.read]) and a LifeLog read
 * ends before START ([H5600LifeLogReader]). Work the person asked for, or a ringing wake-up alarm, runs inside
 * [Through] and is sent anyway.
 */
object WatchQuiet {
    /** Whether the watch of the link with key [address] is busy now; set by the app. */
    @Volatile var busy: (address: String) -> Boolean = { false }

    /** The words of a read or transfer left out while the watch is busy. */
    const val BUSY = "the watch is in a measurement or exercise screen (0x28 b8 bit 04)"

    /** Work that goes to a busy watch anyway, and why (the person's tap, a ringing wake-up alarm). */
    class Through(val why: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Through>
    }

    /** Whether a read of [code] of the watch [address] waits now: busy, not `0x28`, not [through]. Pure. */
    fun holds(address: String, code: Int, through: Through?): Boolean =
        code != WatchCondition.CODE && through == null && runCatching { busy(address) }.getOrDefault(false)

    /** [holds] for the running coroutine. */
    suspend fun holdsNow(address: String, code: Int): Boolean = holds(address, code, coroutineContext[Through])

    /** Whether the running coroutine goes through a busy watch ([Through]). */
    suspend fun through(): Boolean = coroutineContext[Through] != null
}
