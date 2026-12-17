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

    /**
     * What the watch sends, as the link's manager hands it on: the frame ends the read that waits for it and goes to
     * the link's dispatcher, which routes it to the setup. No setup call by hand.
     */
    private fun watchSends(link: WatchLink, hex: String) {
        answer(link, hex)
        link.dispatcher.onReceived(hex.removePrefix("0x"))
    }

    /** The same through the link's dispatcher alone: the 0x28 answers reach the setup as the watch sends them. */
    @Test fun aHeldSetupStartsFromADispatchedClear0x28(): Unit = runBlocking {
        var busy = true
        WatchQuiet.busy = { it == "H2" && busy }
        val gatt = FakeGatt()
        val link = readyLink(links, "H2", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.reset()
        link.dispatcher.onReceived(kind(14).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        assertTrue(setup.isHeld())
        watchSends(link, "0x28 05 20 00 00 FA 00 00 04 00")
        Thread.sleep(200)
        assertTrue("still held after a set bit", setup.isHeld())
        assertFalse("no 0x23 into a busy watch", "w 23" in gatt.writes())
        busy = false
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        waitUntil("0x23 asked (kind 14 starts with the name)") { "w 23" in gatt.writes() }
        assertFalse(setup.isHeld())
    }

    /** Not known busy: the link's first 0x28 still comes before any setup write; its set bit holds the setup. */
    @Test fun aLinkReads0x28BeforeAnySetupWrite(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H3", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 60_000L
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        assertTrue("reads wait for it", setup.isRunning())
        assertFalse("no 0x11 before the 0x28 answer", "w 11" in gatt.writes())
        // Set at the link: held, nothing written.
        watchSends(link, "0x28 05 20 00 00 FA 00 00 04 00")
        Thread.sleep(200)
        assertTrue(setup.isHeld())
        assertFalse(setup.isRunning())
        assertFalse("w 11" in gatt.writes())
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertFalse(setup.isHeld())
    }

    /** A clear first 0x28 starts the setup at once; a watch that does not answer it gets the setup after the wait. */
    @Test fun aClearFirst0x28StartsTheSetupAndNoAnswerStartsItAfterTheWait(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H4", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 60_000L
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertTrue(TestLog.recentEvents().any { it.endsWith("0x28 b8 bit 04 clear: the connection setup starts") })

        val gatt2 = FakeGatt()
        val quiet = readyLink(links, "H5", gatt2).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        quiet.connection.setup.firstConditionWaitMs = 100L
        quiet.connection.setup.reset()
        quiet.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x11 asked without an 0x28 answer", 15_000) { "w 11" in gatt2.writes() }
    }

    @Test fun theHeldSetupReadsTheBusyBit() {
        assertEquals(false, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x04, 0)))
        assertEquals(true, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x01, 0)))
        assertNull(ConnectionSetup.heldSetupAfter(listOf(0x26, 0, 0)))
    }
}
