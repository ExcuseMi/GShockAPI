package org.avmedia.gshockapi.link

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.WatchChannel
import org.avmedia.gshockapi.io.IdleTimeoutRule
import org.avmedia.gshockapi.io.LinkIdleShape
import org.avmedia.gshockapi.io.TransferEndLink
import org.avmedia.gshockapi.io.WatchQuiet
import org.avmedia.gshockapi.log.TestLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The timeout a watch keeps for its own idle link (`0x3A`): 6 s after a reset goes back to 15 s once, and nothing else is touched. */
class IdleTimeoutTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val six = "3A 00 34 01 40 01 04 00 58 02"
    private val fifteen = "3A 00 34 01 40 01 04 00 DC 05"

    @Before fun start() {
        TestLog.clear()
        IdleTimeoutRule.forget()
        IdleTimeoutRule.allowed = { true }
    }

    @After fun back() {
        IdleTimeoutRule.forget()
        IdleTimeoutRule.allowed = { false }
        WatchQuiet.setupHeld = { WatchQuiet.busy(it) }
        org.avmedia.gshockapi.casio.TimeAtSetup.decide = { _, _ -> true }
        TransferEndLink.shape = { LinkIdleShape.DEFAULT }
    }

    /** A watch that holds [value] for `0x3A`; [keeps]: a write changes it. */
    private inner class Watch(val key: String, name: String = "CASIO GBX-H5600", @Volatile var value: String = six, val keeps: Boolean = true, setupDone: Boolean = true) {
        val gatt = FakeGatt()
        val link = testLinks().open(key, gatt)
        @Volatile var answers = true

        init {
            runBlocking {
                check(link.onGattReady().await().ok)
                link.watchInfo.setNameAndModel(name)
                answering(link, gatt) { channel, frame ->
                    if (frame[0] != 0x3A.toByte()) return@answering null
                    if (channel == WatchChannel.ALL_FEATURES) { if (keeps) value = hexOf(frame).removePrefix("0x"); null }
                    else if (answers) "0x$value" else null
                }
                if (setupDone) setupOver()
            }
        }

        suspend fun setupOver() {
            link.connection.keepAlive.onSetup("47 01")
            waitUntil("the setup's stretch ended", ms = 5_000) { !link.fast.held }
        }

        /** What the phone reports after a reset of the watch. */
        fun report(ms: Double = 390.0, latency: Int = 2, units: Int = 600) = link.onIntervalReport(ms, latency, timeoutUnits = units)

        suspend fun newLink() {
            link.onGattLost()
            check(link.onGattReady().await().ok)
            setupOver()
        }

        val reads get() = gatt.ops.count { it == "w 3A" }
        val writes get() = gatt.ops.filter { it.startsWith("w 3A ") }
    }

    private suspend fun line(text: String) = waitUntil(text) { TestLog.recentEvents().any { it.contains(text) } }

    /** Well past the 2 s after a stretch's last read, at whose end it is looked at again. */
    private suspend fun quiet(w: Watch) {
        delay(200)
        waitUntil("the stretch ended", ms = 5_000) { !w.link.fast.held }
        delay(200)
    }

    @Test fun sixSecondsGoBackToFifteenOnceAndNoMoreReadsFollow() = runBlocking {
        val w = Watch("AD:00:00:00:00:01")
        w.report()
        line("Link: the watch's own idle timeout: 0x3A read $six (6 s), written $fifteen (15 s), read back the same")
        assertEquals(listOf("w $fifteen"), w.writes)
        assertEquals("the read and the read back", 2, w.reads)
        w.report()
        quiet(w)
        w.report()
        quiet(w)
        assertEquals(1, w.writes.size)
        assertEquals(2, w.reads)
        // The next link reports 15 s: nothing is asked.
        w.newLink()
        w.report(latency = 4, units = 1500)
        quiet(w)
        assertEquals(2, w.reads)
    }

    @Test fun aRightValueIsNotWritten() = runBlocking {
        val w = Watch("AD:00:00:00:00:02", value = fifteen)
        w.report()
        line("0x3A read $fifteen (15 s), nothing to write")
        quiet(w)
        assertEquals(1, w.reads)
        assertEquals(emptyList<String>(), w.writes)
    }

    @Test fun anotherLengthIsNotWritten() = runBlocking {
        val short = Watch("AD:00:00:00:00:03", value = "3A 00 34 01 40 01 04 00 58")
        short.report()
        line("9 bytes and not 10, nothing written")
        val long = Watch("AD:00:00:00:00:04", value = "$six 00")
        long.report()
        line("11 bytes and not 10, nothing written")
        quiet(long)
        assertEquals(emptyList<String>(), short.writes + long.writes)
    }

    @Test fun onlyTheWatchsOwnIdleShapeWithAShortTimeoutAsks() = runBlocking {
        val w = Watch("AD:00:00:00:00:05")
        w.report(15.0, 1, 500)
        w.report(30.0, 4, 400)
        w.report(30.0, 0, 600)
        w.report(300.0, 0, 1500)
        w.report(390.0, 4, 1500)
        // A shape of the app's own with a short timeout is no value of the watch.
        TransferEndLink.shape = { LinkIdleShape.ofMs(390.0, 390.0, 2, 6_000.0) }
        w.report()
        quiet(w)
        assertEquals(w.gatt.ops.toString(), 0, w.reads)
    }

    @Test fun otherWatchesAreLeftAlone() = runBlocking {
        val w = Watch("AD:00:00:00:00:06", name = "CASIO GW-B5600")
        w.report()
        val ecb = Watch("AD:00:00:00:00:07", name = "CASIO ECB-30")
        ecb.report()
        quiet(ecb)
        assertEquals(0, w.reads + ecb.reads)
    }

    @Test fun aHeldNightWaitsAndTheEndOfTheNextStretchRunsIt() = runBlocking {
        IdleTimeoutRule.allowed = { false }
        val w = Watch("AD:00:00:00:00:08")
        w.report()
        quiet(w)
        assertEquals(0, w.reads)
        IdleTimeoutRule.allowed = { it == "AD:00:00:00:00:08" }
        w.link.fast.hold("health read") { }
        line("read back the same")
        assertEquals(1, w.writes.size)
    }

    @Test fun aBusyWatchWaits() = runBlocking {
        WatchQuiet.setupHeld = { true }
        val w = Watch("AD:00:00:00:00:09")
        w.report()
        quiet(w)
        assertEquals(0, w.reads)
        WatchQuiet.setupHeld = { false }
        w.report()
        line("read back the same")
    }

    /** Busy between the read and the write: no write, and the look counts for nothing. */
    @Test fun aWatchThatGetsBusyAfterTheReadIsNotWritten() = runBlocking {
        val asked = AtomicInteger()
        WatchQuiet.setupHeld = { asked.incrementAndGet() > 1 }
        val w = Watch("AD:00:00:00:00:0A")
        asked.set(0)
        w.report()
        waitUntil("read") { w.reads == 1 }
        quiet(w)
        assertEquals(emptyList<String>(), w.writes)
        WatchQuiet.setupHeld = { false }
        w.report()
        line("read back the same")
        assertEquals(1, w.writes.size)
    }

    /** The setup runs and waits for `0x3A` itself (kind 10): one read and one write, the setup's own; then the value is right. */
    @Test fun theConnectionSetupIsNotDisturbed() = runBlocking {
        val w = Watch("AD:00:00:00:00:0B", setupDone = false)
        org.avmedia.gshockapi.casio.TimeAtSetup.decide = { _, _ -> false }
        w.link.onGattLost()
        check(w.link.onGattReady().await().ok)
        w.report()
        delay(300)
        assertEquals("nothing while the setup runs: ${w.gatt.ops}", 0, w.reads)
        deliver(w.link, "0x10 00 00 00 00 00 00 00 0A 00")
        waitUntil("0x28 asked") { "w 28" in w.gatt.ops }
        deliver(w.link, "0x28 06 17 00 00 FA 00 00 00 00")
        waitUntil("0x11 asked") { "w 11" in w.gatt.ops }
        deliver(w.link, "0x11 01 02 03 04 0F 06 07 08 09 0A 0B 0C")
        waitUntil("0x3B asked") { "w 3B" in w.gatt.ops }
        w.report()
        deliver(w.link, "0x3B 01 02 03")
        waitUntil("the setup's own write") { w.writes.isNotEmpty() }
        w.report()
        delay(300)
        assertEquals(w.gatt.ops.toString(), 1, w.reads)
        waitUntil("the name asked") { "w 23" in w.gatt.ops }
        deliver(w.link, "0x23 41 42 43")
        waitUntil("0x26 asked") { "w 26" in w.gatt.ops }
        deliver(w.link, "0x26 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")
        waitUntil("0x28 asked again") { w.gatt.ops.count { it == "w 28" } == 2 }
        deliver(w.link, "0x28 06 17 00 00 FA 00 00 00 00")
        waitUntil("looked at after the setup: ${TestLog.recentEvents()} ${w.gatt.ops}", ms = 8_000) { TestLog.recentEvents().any { it.contains("0x3A read $fifteen (15 s), nothing to write") } }
        assertEquals(listOf("w $fifteen"), w.writes)
    }

    @Test fun otherHeldWorkGoesFirst() = runBlocking {
        val w = Watch("AD:00:00:00:00:0C")
        w.link.fast.hold("time sync") {
            w.report()
            delay(300)
            assertEquals(0, w.reads)
        }
        line("read back the same")
    }

    @Test fun aValueTheWatchDoesNotKeepIsTriedThreeTimesADayAndOncePerLink() = runBlocking {
        val clock = WatchQuiet.clock
        var now = 1_000_000L
        WatchQuiet.clock = { now }
        try {
            val w = Watch("AD:00:00:00:00:0D", keeps = false)
            repeat(5) {
                w.report()
                delay(200)
                w.report()
                quiet(w)
                w.newLink()
            }
            assertEquals(3, w.writes.size)
            assertTrue(TestLog.recentEvents().any { it.endsWith("read back $six, not kept") })
            now += IdleTimeoutRule.WINDOW_MS
            w.report()
            waitUntil("again a day later") { w.writes.size == 4 }
        } finally {
            WatchQuiet.clock = clock
        }
    }

    /** The link drops under the read: nothing of it reaches the next link. */
    @Test fun aDropEndsTheCheck() = runBlocking {
        val w = Watch("AD:00:00:00:00:0E")
        w.answers = false
        w.report()
        waitUntil("read asked") { w.reads == 1 }
        w.newLink()
        w.answers = true
        deliver(w.link, "0x$six")
        quiet(w)
        assertEquals(1, w.reads)
        assertEquals(emptyList<String>(), w.writes)
    }

    @Test fun theManagerHandsTheTimeoutOver() {
        val manager = java.io.File("src/main/java/org/avmedia/gshockapi/ble/IGShockManager.kt").readText()
        assertTrue("link().onIntervalReport(ms, latency, now, timeout)" in manager)
    }
}
