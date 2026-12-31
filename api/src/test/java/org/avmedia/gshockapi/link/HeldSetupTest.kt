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

    @After fun tearDown() {
        // Ends each link's setup hold: its 60 s backstop wrote into the shared log of a later test.
        links.all().forEach { it.onGattLost() }
        WatchQuiet.busy = { false }
        WatchQuiet.setupHeld = { WatchQuiet.busy(it) }
        WatchQuiet.verdict = { _, f, _ -> org.avmedia.gshockapi.io.WatchCondition.noChange(f) == true }
    }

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

    /**
     * A bit that stays set past the app's safety net (a long workout): the app's verdict lets it go, so a new link's
     * set first 0x28 does not hold the setup.
     */
    @Test fun aSetBitTheAppLetGoDoesNotHoldANewLink(): Unit = runBlocking {
        WatchQuiet.verdict = { _, _, _ -> false }
        val gatt = FakeGatt()
        val link = readyLink(links, "H6", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 60_000L
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        watchSends(link, "0x28 05 20 00 00 FA 00 00 04 00")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertFalse(setup.isHeld())
        assertTrue(TestLog.recentEvents().any { it.endsWith("let go by the app (safety net): the connection setup starts") })
    }

    /** Held with the bit still set, then the app's safety net lets it go (no clear 0x28 ever comes): the hold's end starts the setup. */
    @Test fun theEndOfTheAppsHoldStartsAHeldSetup(): Unit = runBlocking {
        var held = true
        WatchQuiet.setupHeld = { it == "H7" && held }
        WatchQuiet.verdict = { _, _, _ -> held }
        val gatt = FakeGatt()
        val link = readyLink(links, "H7", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        watchSends(link, "0x28 05 20 00 00 FA 00 00 04 00")
        Thread.sleep(100)
        assertTrue(setup.isHeld())
        WatchQuiet.holdEnded("H7")
        assertTrue("still held while the app holds", setup.isHeld())
        held = false
        WatchQuiet.holdEnded("H7")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertFalse(setup.isHeld())
        WatchQuiet.holdEnded("H7")
        Thread.sleep(100)
        assertEquals("started once", 1, gatt.writes().count { it.startsWith("w 11") })
    }

    /**
     * Asking whether the watch is busy at the kind answer lets the app's safety net end its hold, and that end starts
     * the held setup at once (from inside the ask): the kind answer then leaves the started setup alone.
     */
    @Test fun aHoldThatEndsWhileTheKindAnswerAsksStartsTheSetupOnce(): Unit = runBlocking {
        var asked = 0
        WatchQuiet.setupHeld = { a -> if (a != "H11") false else { asked++; if (asked == 1) WatchQuiet.holdEnded("H11"); false } }
        val gatt = FakeGatt()
        val link = readyLink(links, "H11", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 60_000L
        setup.reset()
        TestLog.clear()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        assertFalse(setup.isHeld())
        assertTrue(setup.isRunning())
        assertFalse("not turned back into the first 0x28 wait", TestLog.recentEvents().any { it.contains("0x28 read first, the setup starts from its answer") })
        // The started setup goes on with the watch's answers.
        watchSends(link, "0x11 00 00 00 00 04 00 00 00 00 00 00")
        waitUntil("0x11 written back") { TestLog.recentEvents().any { it.endsWith("0x11 written with bit 2 of byte 4 cleared") } }
    }

    /** A clear 0x28 while a LifeLog transfer runs does not start the setup mid-transfer: it starts when the transfer ends. */
    @Test fun aClear0x28DuringATransferDefersTheHeldSetup(): Unit = runBlocking {
        var transfer = false
        val gatt = FakeGatt()
        val link = readyLink(links, "H8", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 60_000L
        setup.busy = { transfer }
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        transfer = true
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        Thread.sleep(150)
        assertFalse("no 0x11 during the transfer", "w 11" in gatt.writes())
        assertFalse(setup.isRunning())
        transfer = false
        setup.onTransferEnded()
        waitUntil("0x28 asked again") { gatt.writes().count { it == "w 28" } >= 2 }
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
    }

    /** A known busy watch whose 0x28 answer got lost: it is read once more after a few seconds, not again. */
    @Test fun aLostAnswerOfAKnownBusyWatchIsReadOnceMore(): Unit = runBlocking {
        WatchQuiet.setupHeld = { it == "H9" }
        val gatt = FakeGatt()
        val link = readyLink(links, "H9", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.heldRereadMs = 100L
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        // The unanswered request holds the link's queue until its own timeout; the read once more goes after it.
        waitUntil("0x28 asked again", 15_000) { gatt.writes().count { it == "w 28" } >= 2 }
        Thread.sleep(400)
        assertEquals("once more only", 2, gatt.writes().count { it == "w 28" })
        assertTrue(setup.isHeld())

        // An answer in time: no second read.
        val gatt2 = FakeGatt()
        WatchQuiet.setupHeld = { it == "H10" }
        val link2 = readyLink(links, "H10", gatt2).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        link2.connection.setup.heldRereadMs = 300L
        link2.connection.setup.reset()
        link2.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt2.writes() }
        watchSends(link2, "0x28 05 20 00 00 FA 00 00 04 00")
        Thread.sleep(600)
        assertEquals(1, gatt2.writes().count { it == "w 28" })
    }

    /** A watch whose 0x28 keeps b8 bit 04 set until its read number [clearAt], answering the setup's reads. */
    private fun busyWatch(link: WatchLink, gatt: FakeGatt, clearAt: Int = Int.MAX_VALUE, manager: String = "0x39 00", asks: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger()) = answering(link, gatt) { _, f ->
        when {
            f.size != 1 -> null
            f[0] == 0x28.toByte() -> "0x28 05 20 00 00 FA 00 00 %02X 00".format(if (asks.incrementAndGet() >= clearAt) 0 else 4)
            f[0] == 0x23.toByte() -> "0x23 43 41 53 49 4F"
            f[0] == 0x26.toByte() -> "0x26 00 00"
            f[0] == 0x20.toByte() -> "0x20 23 07"
            f[0] == 0x39.toByte() -> manager
            else -> null
        }
    }

    /**
     * The watch ends a link of kind 14 whose setup does not come (44 to 45 s): past the limit the setup runs with the
     * bit still set, in its usual order, its last write the 39 05 that leaves the time alone; no time goes.
     */
    @Test fun aHeldSetupOfALinkTheWatchMadeStartsAtTheLimit(): Unit = runBlocking {
        WatchQuiet.busy = { it == "H20" }
        val gatt = FakeGatt()
        val link = readyLink(links, "H20", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.heldLimitMs = 1_000L
        busyWatch(link, gatt)
        setup.reset()
        link.dispatcher.onReceived(kind(14).removePrefix("0x"))
        waitUntil("0x28 read once more halfway") { gatt.writes().count { it == "w 28" } == 2 }
        assertTrue("held until the limit", setup.isHeld())
        assertTrue("only 0x28 before it", gatt.writes().none { it.startsWith("w 23") || it.startsWith("w 39") })
        waitUntil("39 05 written") { "w 39 05" in gatt.writes() }
        assertFalse(setup.isHeld())
        val after = gatt.writes().dropWhile { it != "w 23" }
        assertEquals(listOf("w 23", "w 23 43 41 53 49 4F", "w 26", "w 28", "w 20", "w 28", "w 39", "w 39 05"), after)
    }

    /** The two other values of a watch still busy at the limit: 39 04 is answered with itself, 39 02 (held by the app) with nothing. */
    @Test fun theOtherAnswersOfAWatchStillBusyAtTheLimit(): Unit = runBlocking {
        for ((key, manager, answer) in listOf(Triple("H24", "0x39 04", listOf("w 39 04")), Triple("H25", "0x39 02", emptyList()))) {
            val gatt = FakeGatt()
            val link = readyLink(links, key, gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
            val setup = link.connection.setup
            setup.heldLimitMs = 300L
            setup.timeWhenAsked = { false }
            busyWatch(link, gatt, manager = manager)
            setup.reset()
            assertFalse(setup.busyAtLink)
            link.dispatcher.onReceived(kind(14).removePrefix("0x"))
            waitUntil("$manager: the setup's steps ended", 10_000) { setup.isEnded() }
            assertTrue(setup.busyAtLink)
            Thread.sleep(300)
            assertEquals(manager, listOf("w 23", "w 23 43 41 53 49 4F", "w 26", "w 28", "w 20", "w 28", "w 39") + answer, gatt.writes().dropWhile { it != "w 23" })
            assertFalse("over only with 47 01", setup.isOver())
            setup.onWatchSetupDone()
            assertTrue(setup.isOver())
        }
    }

    /** The limit came during a transfer: the setup waits for its end and starts then, the bit still set. */
    @Test fun theLimitDuringATransferStartsTheSetupAtItsEnd(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H26", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        var transfer = false
        setup.busy = { transfer }
        setup.heldLimitMs = 600L
        busyWatch(link, gatt)
        TestLog.clear()
        setup.reset()
        link.dispatcher.onReceived(kind(14).removePrefix("0x"))
        waitUntil("held") { TestLog.recentEvents().any { it.contains("bit 04 set at the link") } }
        transfer = true
        waitUntil("the limit") { TestLog.recentEvents().any { it.contains("a transfer is active: it starts when the transfer ends") } }
        Thread.sleep(200)
        assertFalse("w 23" in gatt.writes())
        transfer = false
        setup.onTransferEnded()
        waitUntil("the setup after the transfer") { "w 39 05" in gatt.writes() }
        assertEquals("one setup", 1, gatt.writes().count { it == "w 23" })
    }

    /** The screen closed: the read halfway finds the bit clear and starts the setup, once. */
    @Test fun theReadHalfwayStartsAHeldSetupWhoseScreenClosed(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H21", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.heldLimitMs = 1_000L
        busyWatch(link, gatt, clearAt = 2)
        TestLog.clear()
        setup.reset()
        link.dispatcher.onReceived(kind(14).removePrefix("0x"))
        waitUntil("39 03 written") { "w 39 03" in gatt.writes() }
        Thread.sleep(1_200)
        assertEquals("one setup", 1, gatt.writes().count { it == "w 23" })
        assertFalse(TestLog.recentEvents().any { it.contains("still set 1 s after the link came") })
    }

    /** A link the phone made (kind 0) has shown no such end: its setup writes wait on. A link that ended starts nothing. */
    @Test fun theLimitIsForLinksTheWatchMadeAndEndsWithTheLink(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H22", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        link.connection.setup.heldLimitMs = 200L
        busyWatch(link, gatt)
        link.connection.setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("held") { "w 28" in gatt.writes() }
        Thread.sleep(500)
        assertTrue(link.connection.setup.isHeld())
        assertFalse("w 11" in gatt.writes())

        val gatt2 = FakeGatt()
        val gone = readyLink(links, "H23", gatt2).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        gone.connection.setup.heldLimitMs = 400L
        busyWatch(gone, gatt2)
        gone.connection.setup.reset()
        gone.dispatcher.onReceived(kind(14).removePrefix("0x"))
        waitUntil("held") { "w 28" in gatt2.writes() }
        gone.connection.setup.onLinkLost()
        Thread.sleep(700)
        assertFalse("w 23" in gatt2.writes())
    }

    /** The first 0x28 answer and the fallback timer: the setup starts once, and the timer is cancelled by the answer. */
    @Test fun theFallbackTimerAndTheFirstAnswerStartTheSetupOnce(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "H11", gatt).also { it.watchInfo.setNameAndModel("CASIO DW-H5600") }
        val setup = link.connection.setup
        setup.firstConditionWaitMs = 150L
        setup.reset()
        link.dispatcher.onReceived(kind(0).removePrefix("0x"))
        waitUntil("0x28 asked") { "w 28" in gatt.writes() }
        watchSends(link, "0x28 05 20 00 00 FA 00 00 00 00")
        waitUntil("0x11 asked") { "w 11" in gatt.writes() }
        Thread.sleep(400)
        assertEquals(1, gatt.writes().count { it.startsWith("w 11") })
        assertFalse(TestLog.recentEvents().any { it.contains("no 0x28 answer in 150 ms") })
        // Both at once from many threads: still one start.
        repeat(20) {
            val g = FakeGatt()
            val l = readyLink(links, "H12-$it", g).also { x -> x.watchInfo.setNameAndModel("CASIO DW-H5600") }
            l.connection.setup.firstConditionWaitMs = 20L
            l.connection.setup.reset()
            l.dispatcher.onReceived(kind(0).removePrefix("0x"))
            waitUntil("0x28 asked") { "w 28" in g.writes() }
            Thread.sleep(18)
            watchSends(l, "0x28 05 20 00 00 FA 00 00 00 00")
            Thread.sleep(150)
            assertEquals("one setup start", 1, g.writes().count { w -> w.startsWith("w 11") })
        }
    }

    @Test fun theHeldSetupReadsTheBusyBit() {
        assertEquals(false, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x04, 0)))
        assertEquals(true, ConnectionSetup.heldSetupAfter(listOf(0x28, 5, 0x20, 0, 0, 0xFA, 0, 0, 0x01, 0)))
        assertNull(ConnectionSetup.heldSetupAfter(listOf(0x26, 0, 0)))
    }
}
