package org.avmedia.gshockapi.link

import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.CasioConstants
import org.avmedia.gshockapi.casio.ConnectionSetup
import org.avmedia.gshockapi.casio.WatchLink as SingleWatchLink
import org.avmedia.gshockapi.io.WatchQuiet
import org.avmedia.gshockapi.log.TestLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * A watch busy when its link came (in a measurement screen, or busy with reason 4): a new link alone does not free it.
 * The setup writes nothing (no 0x11, no 0x23) and reads only 0x28; a clear 0x28 starts the setup.
 */
class HeldSetupTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val links = testLinks()

    @After fun tearDown() { WatchQuiet.busy = { false } }

    private fun answer(link: WatchLink, hex: String) =
        link.onNotification(CasioConstants.CASIO_ALL_FEATURES_CHARACTERISTIC_UUID, SingleWatchLink.parseHex(hex))

    private fun kind(k: Int) = "0x10 17 62 07 38 85 CD 7F %02X 03 0F FF FF FF FF 24 00 00 00".format(k)

    @Test fun aBusyWatchGetsNoSetupWriteUntilAClear0x28(): Unit = runBlocking {
        var busy = true
        WatchQuiet.busy = { it == "H1" && busy }
        val gatt = FakeGatt()
        val link = readyLink(links, "H1", gatt)
        val setup = link.connection.setup
        setup.reset()
        setup.onKind(kind(0))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        assertTrue(setup.isHeld())
        assertFalse("no 0x11 into a busy watch", "w 11" in gatt.writes())
        // Still set: nothing more.
        answer(link, "0x28 05 20 00 00 FA 00 00 04 00")
        setup.on28("0x28 05 20 00 00 FA 00 00 04 00")
        assertTrue(setup.isHeld())
        assertFalse("w 11" in gatt.writes())
        // Clear: the setup starts with its first step.
        busy = false
        answer(link, "0x28 05 20 00 00 FA 00 00 00 00")
        setup.on28("0x28 05 20 00 00 FA 00 00 00 00")
        assertFalse(setup.isHeld())
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertTrue(TestLog.recentEvents().any { it.endsWith("0x28 b8 bit 04 clear: the held connection setup starts") })
    }

    @Test fun theHeldSetupReadsTheBusyBit() {
        assertEquals(false, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x04, 0)))
        assertEquals(true, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x01, 0)))
        assertNull(ConnectionSetup.heldSetupAfter(listOf(0x26, 0, 0)))
    }
}
