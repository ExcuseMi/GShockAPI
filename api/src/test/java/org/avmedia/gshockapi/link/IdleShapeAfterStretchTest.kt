package org.avmedia.gshockapi.link

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.io.LinkIdleShape
import org.avmedia.gshockapi.io.TransferEndLink
import org.avmedia.gshockapi.log.TestLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The end of a held stretch (connection setup, settings read): the set idle shape once on convoy, nothing by default. */
class IdleShapeAfterStretchTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val frame = "w 04 01 F0 00 F0 00 00 00 DC 05"

    @After fun back() {
        TransferEndLink.shape = { LinkIdleShape.DEFAULT }
    }

    /** A [FakeGatt] whose interval and latency the test sets (null: not reported). */
    private class IntervalGatt(val fake: FakeGatt = FakeGatt()) : LinkGatt by fake {
        @Volatile var ms: Double? = null
        @Volatile var latency: Int? = null
        override fun connectionIntervalMs(): Double? = ms
        override fun connectionLatency(): Int? = latency
    }

    private val gatts = HashMap<WatchLink, IntervalGatt>()

    private suspend fun link(name: String, key: String): Pair<WatchLink, FakeGatt> {
        val gatt = IntervalGatt()
        val link = testLinks().open(key, gatt)
        check(link.onGattReady().await().ok)
        link.watchInfo.setNameAndModel(name)
        gatts[link] = gatt
        return link to gatt.fake
    }

    private suspend fun stretchEnds(link: WatchLink) {
        waitUntil("the stretch ended", ms = 5_000) { !link.fast.held }
        delay(200)
    }

    private fun idleFrames(gatt: FakeGatt) = gatt.ops.count { it.startsWith("w 04 01") }

    @Test fun theDefaultSendsNothingAtTheEndOfAStretch() = runBlocking {
        TestLog.clear()
        val (link, gatt) = link("CASIO GBX-H5600", "AC:00:00:00:00:01")
        stretchEnds(link)
        link.fast.hold("settings read") { }
        stretchEnds(link)
        assertEquals(gatt.ops.toString(), 0, idleFrames(gatt))
        assertTrue(TestLog.recentEvents().none { it.contains("idle shape asked") })
    }

    @Test fun aSetShapeGoesOutOnceAtTheEndOfEachStretch() = runBlocking {
        TransferEndLink.shape = { LinkIdleShape.ofMs(300.0, 300.0, 0, 15_000.0) }
        TestLog.clear()
        val (link, gatt) = link("CASIO GBX-H5600", "AC:00:00:00:00:02")
        stretchEnds(link)
        assertEquals("after the connection setup: ${gatt.ops}", 1, gatt.ops.count { it == frame })
        link.fast.hold("settings read") { }
        stretchEnds(link)
        assertEquals("after the settings read: ${gatt.ops}", 2, gatt.ops.count { it == frame })
        val lines = TestLog.recentEvents()
        assertTrue(lines.toString(), lines.any { it.endsWith("Link: idle shape asked after the connection setup: 300 ms, latency 0, timeout 15 s (set)") })
        assertTrue(lines.toString(), lines.any { it.endsWith("Link: idle shape asked after the settings read: 300 ms, latency 0, timeout 15 s (set)") })
    }

    @Test fun aStretchWithALifeLogReadOrAnAskAlreadyMadeSendsNothingMore() = runBlocking {
        TransferEndLink.shape = { LinkIdleShape.ofMs(300.0, 300.0, 0, 15_000.0) }
        val (link, gatt) = link("CASIO GBX-H5600", "AC:00:00:00:00:03")
        stretchEnds(link)
        val before = idleFrames(gatt)
        link.fast.hold("settings read") { link.fast.hold(LinkSpeedHold.LIFELOG_READ) { } }
        stretchEnds(link)
        link.fast.hold("settings read") { link.idle.asked("workout transfer", LinkIdleShape.DEFAULT, "default", System.currentTimeMillis()) }
        stretchEnds(link)
        assertEquals(gatt.ops.toString(), before, idleFrames(gatt))
    }

    @Test fun aWatchWithoutTheLifeLogGetsNoFrame() = runBlocking {
        TransferEndLink.shape = { LinkIdleShape.ofMs(300.0, 300.0, 0, 15_000.0) }
        val (link, gatt) = link("CASIO GW-B5600", "AC:00:00:00:00:04")
        stretchEnds(link)
        link.fast.hold("settings read") { }
        stretchEnds(link)
        assertEquals(gatt.ops.toString(), 0, idleFrames(gatt))
    }

    @Test fun noAskWhileTheLinkIsStillShortThenOnTheWatchsIdleReport() = runBlocking {
        TransferEndLink.shape = { LinkIdleShape.ofMs(300.0, 300.0, 0, 15_000.0) }
        TestLog.clear()
        val (link, gatt) = link("CASIO GBX-H5600", "AC:00:00:00:00:05")
        gatts[link]!!.ms = 15.0
        gatts[link]!!.latency = 1
        stretchEnds(link)
        link.fast.hold("settings read") { }
        stretchEnds(link)
        assertEquals("ignored while short: ${gatt.ops}", 0, idleFrames(gatt))
        assertTrue(TestLog.recentEvents().any { it.endsWith("Link: idle shape not asked after the settings read: the link is still short (15 ms, latency 1), asked on the watch's idle report") })

        // The watch drops to its own idle interval: the set shape asked once on that report.
        gatts[link]!!.ms = 390.0
        link.onIntervalReport(390.0, 4)
        waitUntil("the frame went out") { gatt.ops.count { it == frame } == 1 }
        assertTrue(TestLog.recentEvents().any { it.endsWith("Link: idle shape asked after the watch's idle report (390 ms, latency 4): 300 ms, latency 0, timeout 15 s (set)") })
        // Its own shape reported: nothing more; another idle report soon after: not again.
        link.onIntervalReport(300.0, 0)
        link.onIntervalReport(390.0, 4)
        delay(200)
        assertEquals(gatt.ops.toString(), 1, gatt.ops.count { it == frame })
        // Later (past the re-ask wait) the next idle report asks once more.
        link.idleReaskMs = 0
        link.onIntervalReport(390.0, 4)
        waitUntil("asked again") { gatt.ops.count { it == frame } == 2 }
    }

    @Test fun anIdleReportAsksNothingWithTheDefaultWhileShortOrDuringWork() = runBlocking {
        val (link, gatt) = link("CASIO GBX-H5600", "AC:00:00:00:00:06")
        stretchEnds(link)
        link.idleReaskMs = 0
        link.onIntervalReport(390.0, 4)
        TransferEndLink.shape = { LinkIdleShape.ofMs(300.0, 300.0, 0, 15_000.0) }
        link.onIntervalReport(15.0, 1)
        link.onIntervalReport(30.0, 0)
        link.fast.hold("settings read") { link.onIntervalReport(390.0, 4) }
        delay(200)
        assertEquals(gatt.ops.toString(), 0, idleFrames(gatt))
    }
}
