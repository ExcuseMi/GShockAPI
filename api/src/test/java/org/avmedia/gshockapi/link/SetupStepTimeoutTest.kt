package org.avmedia.gshockapi.link

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.CasioConstants
import org.avmedia.gshockapi.casio.WatchLink as SingleWatchLink
import org.avmedia.gshockapi.log.TestLog
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * A setup step whose answer never comes (a read that timed out or was refused) ends the setup on that link after its
 * step time: before, the setup stayed "running" for the whole link and every settings read waited 20 s for it.
 */
class SetupStepTimeoutTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val links = testLinks()

    private val kind1 = "0x10 17 62 07 38 85 CD 7F 01 03 0F FF FF FF FF 24 00 00 00"
    private val clear28 = "0x28 05 20 00 00 FA 00 00 00 00"

    private suspend fun started(gatt: FakeGatt, stepMs: Long): WatchLink {
        val link = readyLink(links, "S", gatt)
        val setup = link.connection.setup
        setup.stepTimeoutMs = stepMs
        setup.reset()
        setup.onKind(kind1)
        waitUntil("0x28 asked") { gatt.writes() == listOf("w 28") }
        link.onNotification(CasioConstants.CASIO_ALL_FEATURES_CHARACTERISTIC_UUID, SingleWatchLink.parseHex(clear28))
        setup.on28(clear28)
        waitUntil("0x11 asked") { gatt.writes() == listOf("w 28", "w 11") }
        return link
    }

    @Test fun aStepWithoutAnswerEndsTheSetupAfterItsTime() = runBlocking {
        TestLog.clear()
        val link = started(FakeGatt(), 200)
        assertTrue(link.connection.setup.isRunning())
        waitUntil("the setup ended", 3_000) { !link.connection.setup.isRunning() }
        assertTrue(TestLog.recentEvents().any { "connection setup ended at WAIT_11" in it })
    }

    @Test fun aSetupThatMovesIsNotEnded() = runBlocking {
        val gatt = FakeGatt()
        val link = started(gatt, 1_000)
        val setup = link.connection.setup
        delay(600)
        // The 0x11 answer: the setup moves on to the name (0x23).
        link.onNotification(CasioConstants.CASIO_ALL_FEATURES_CHARACTERISTIC_UUID, SingleWatchLink.parseHex("0x11 00 00 00 00 04 00"))
        setup.onBle("0x11 00 00 00 00 04 00")
        waitUntil("0x23 asked") { "w 23" in gatt.writes() }
        delay(700)
        assertTrue("1.3 s after the start, 0.7 s after its last move", setup.isRunning())
        waitUntil("the setup ended at the name step", 3_000) { !setup.isRunning() }
    }
}
