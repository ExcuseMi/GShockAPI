package org.avmedia.gshockapi.link

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.WatchChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The short connection interval for a transfer: asked at its start, and taken back only when the watch did not do it. */
class TransferLinkSpeedTest {
    private class Radio(@Volatile var interval: Double? = 390.0, private val accepts: Boolean = true) : LinkGatt {
        val asked = CopyOnWriteArrayList<String>()

        override suspend fun write(channel: WatchChannel, frame: ByteArray): Boolean = true

        override fun requestConnectionSpeed(fast: Boolean): Boolean {
            asked += if (fast) "fast" else "slow"
            return accepts
        }

        override fun connectionIntervalMs(): Double? = interval
    }

    private val lines = CopyOnWriteArrayList<String>()
    @Volatile private var busy = false

    private fun speed(radio: Radio, releaseAfterMs: Long = 80L) =
        TransferLinkSpeed({ radio }, CoroutineScope(SupervisorJob() + Dispatchers.IO), busy = { busy }, log = { lines += it })
            .also { it.releaseAfterMs = releaseAfterMs }

    @Test fun aTransferOnTheLongIntervalAsksForTheShortOne() {
        val radio = Radio()
        speed(radio).begin("LifeLog read")
        assertEquals(listOf("fast"), radio.asked.toList())
        assertEquals(listOf("Link: short interval asked for the LifeLog read (now 390 ms)"), lines.toList())
    }

    /** The watch slows a short link down by itself seconds later (field log 0.1.205), so a short link is asked too. */
    @Test fun aLinkThatIsShortAlreadyIsStillAsked() {
        val radio = Radio(interval = 30.0)
        val s = speed(radio)
        s.begin("LifeLog read")
        assertEquals(listOf("fast"), radio.asked.toList())
        assertEquals(listOf("Link: short interval asked for the LifeLog read (now 30 ms)"), lines.toList())
    }

    /** The watch asked for its long interval again by itself (as before this existed): the phone asks nothing. */
    @Test fun aWatchThatWentBackByItselfIsLeftAlone() = runBlocking {
        val radio = Radio()
        val s = speed(radio)
        s.begin("LifeLog read")
        radio.interval = 15.0
        s.end()
        radio.interval = 390.0
        delay(300)
        assertEquals(listOf("fast"), radio.asked.toList())
        assertTrue(lines.toString(), lines.last() == "Link: back at 390 ms after the transfer, nothing asked")
    }

    /** The watch did not ask: the link is not left short, the phone asks for the power-saving interval. */
    @Test fun aLinkStillShortAfterTheWaitIsAskedBack() = runBlocking {
        val radio = Radio()
        val s = speed(radio)
        s.begin("LifeLog read")
        radio.interval = 15.0
        s.end()
        assertEquals("nothing is taken back right at the end (a workout read may follow)", listOf("fast"), radio.asked.toList())
        delay(300)
        assertEquals(listOf("fast", "slow"), radio.asked.toList())
        assertTrue(lines.toString(), lines.last() == "Link: still at 15 ms 0 s after the transfer, power-saving interval asked")
    }

    /** A second read within the wait keeps the link short: nothing is taken back between the two. */
    @Test fun aNewTransferWithinTheWaitKeepsTheLinkShort() = runBlocking {
        val radio = Radio()
        val s = speed(radio, releaseAfterMs = 200L)
        s.begin("LifeLog read")
        radio.interval = 15.0
        s.end()
        delay(100)
        s.begin("LifeLog read")
        delay(250)
        assertEquals("the first read's check ended with the second read's start", listOf("fast", "fast"), radio.asked.toList())
        s.end()
        delay(400)
        assertEquals(listOf("fast", "fast", "slow"), radio.asked.toList())
    }

    /** A workout read still runs when the wait is over (it sets the interval itself): the check comes again after it. */
    @Test fun theWayBackWaitsForARunningTransfer() = runBlocking {
        val radio = Radio()
        val s = speed(radio)
        s.begin("LifeLog read")
        radio.interval = 15.0
        busy = true
        s.end()
        delay(300)
        assertEquals(listOf("fast"), radio.asked.toList())
        busy = false
        delay(300)
        assertEquals(listOf("fast", "slow"), radio.asked.toList())
    }

    /** A drop: the next connection has its own interval, nothing is asked on it for the old one. */
    @Test fun aDroppedLinkIsNotAskedBack() = runBlocking {
        val radio = Radio()
        val s = speed(radio)
        s.begin("LifeLog read")
        radio.interval = 15.0
        s.onLinkLost()
        s.end()
        delay(300)
        assertEquals(listOf("fast"), radio.asked.toList())
    }

    /** A phone that cannot ask, or reports no interval: nothing is taken back, since nothing changed. */
    @Test fun aRequestThatCouldNotBeMadeLeavesNothingToTakeBack() = runBlocking {
        val radio = Radio(interval = null, accepts = false)
        val s = speed(radio)
        s.begin("LifeLog read")
        s.end()
        delay(300)
        assertEquals(listOf("fast"), radio.asked.toList())
        assertEquals(listOf("Link: the short interval could not be asked for the LifeLog read (now interval unknown)"), lines.toList())
    }
}
