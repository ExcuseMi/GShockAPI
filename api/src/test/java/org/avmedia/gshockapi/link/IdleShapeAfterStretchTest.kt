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

    private suspend fun link(name: String, key: String): Pair<WatchLink, FakeGatt> {
        val gatt = FakeGatt()
        val link = readyLink(testLinks(), key, gatt)
        link.watchInfo.setNameAndModel(name)
        return link to gatt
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
}
