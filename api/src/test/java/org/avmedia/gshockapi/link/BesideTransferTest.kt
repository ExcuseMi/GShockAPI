package org.avmedia.gshockapi.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CasioConstants
import org.avmedia.gshockapi.casio.NotificationSender
import org.avmedia.gshockapi.log.TestLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** One write between two frames of the transfer that holds the link ([WatchJobQueue.besideTransfer]), and a ringing call sent that way. */
class BesideTransferTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val links = testLinks()

    private fun frames(n: Int) = (0 until n).map { "w B0 %02X".format(it) }

    /** A transfer of [n] frames that never yields; the watch answers its first. */
    private fun transfer(link: WatchLink, n: Int = 20, rule: OnDisconnect = OnDisconnect.WAIT) =
        link.submit(spec("transfer", JobPriority.BACKGROUND, rule = rule)) {
            for (i in 0 until n) {
                exchange(GetSetMode.DATA_REQUEST, bytes(0xB0, i))
                if (i == 0) link.onNotification(CasioConstants.CASIO_DATA_REQUEST_CHARACTERISTIC_UUID, bytes(0xB0))
            }
        }

    @Test fun oneWriteGoesBetweenTwoFramesAndOnlyOfATransfer(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "A", gatt)
        val beside = { link.jobs.besideTransfer(GetSetMode.NOTIFY, bytes(0x01)) { true } }
        assertNull("no job", beside())
        link.submit(spec("command", JobPriority.COMMAND)) { assertNull("a command holds it", beside()) }.await()
        val out = CompletableDeferred<Boolean>()
        gatt.onWrite = { f -> if (f[0] == 0xB0.toByte() && f[1].toInt() == 7) launch { out.complete(beside()!!.await().ok) } }
        assertTrue(transfer(link).await().ok)
        assertTrue(out.await())
        val w = gatt.writes()
        assertEquals("the transfer's frames in their order", frames(20), w - "w 01")
        assertTrue("$w", w.indexOf("w 01") in 8..10)
        assertNull("it ended", beside())
    }

    @Test fun oneNoLongerWantedAtItsTurnIsNotWritten(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = readyLink(links, "A", gatt)
        link.submit(spec("transfer", JobPriority.BACKGROUND)) {
            val out = link.jobs.besideTransfer(GetSetMode.NOTIFY, bytes(0x01)) { false }!!.await()
            assertFalse(out.ok)
        }.await().let { assertTrue("$it", it.ok) }
        assertEquals(emptyList<String>(), gatt.writes())
    }

    @Test fun theOpeningLastsUntilTheWatchAnswersTheFirstRequest(): Unit = runBlocking {
        val link = readyLink(links, "A", FakeGatt())
        val drsp = CasioConstants.CASIO_DATA_REQUEST_CHARACTERISTIC_UUID
        assertFalse("no transfer", link.jobs.transferOpening())
        repeat(2) {
            link.submit(spec("transfer", JobPriority.BACKGROUND)) {
                assertTrue("nothing asked", link.jobs.transferOpening())
                link.onNotification(drsp, bytes(0))
                assertTrue("a late frame of an earlier transfer is no answer", link.jobs.transferOpening())
                exchange(GetSetMode.DATA_REQUEST, bytes(0xB0))
                assertTrue("not answered", link.jobs.transferOpening())
                link.onNotification(drsp, bytes(0xB0))
                assertFalse("answered", link.jobs.transferOpening())
            }.await().let { assertTrue("$it", it.ok) }
        }
    }

    /** The link drops while the call is on the air in a transfer: still ringing it goes out once on the next link, ended not again. */
    @Test fun aDropDuringTheWriteSendsTheCallOnceMoreOnlyWhileItRings(): Unit = runBlocking {
        for (ended in listOf(false, true)) {
            val gatt = FakeGatt()
            val link = readyLink(links, "A$ended", gatt)
            val sender = link.notifications.sender
            sender.holdPollMs = 5
            val onAir = CompletableDeferred<Unit>()
            val hold = CompletableDeferred<Unit>()
            gatt.onWrite = { f -> if (f[0] == 0x01.toByte() && !hold.isCompleted) { gatt.hold = hold; onAir.complete(Unit) } }
            val read = transfer(link, 200, OnDisconnect.CANCEL)
            sender.busy = { !read.isCompleted }
            val began = java.util.concurrent.atomic.AtomicInteger()
            val call = sender.send(bytes(1, 2, 3), urgent = true, ringing = true, begun = { began.incrementAndGet() })
            onAir.await()
            assertEquals("told before the write", 1, began.get())
            gatt.down = true
            link.onGattLost()
            if (ended) call.cancel()
            hold.complete(Unit)
            assertEquals(FailReason.DISCONNECTED, (read.await() as JobOutcome.Failed).reason)
            delay(100) // the write failed by now, not on the next link
            gatt.down = false
            link.onGattReady().await()
            if (!ended) assertEquals(NotificationSender.Outcome.SENT, withTimeout(5_000) { call.await() })
            assertEquals(NotificationSender.Outcome.SENT, withTimeout(5_000) { sender.send(bytes(9)).await() })
            assertEquals("ended=$ended", if (ended) 1 else 2, gatt.writes().count { it == "w 01 02 03" })
        }
    }

    /** Every pause, stop and start of the watch is a line, once per change. */
    @Test fun theWatchsPausesAreInTheLogOncePerChange(): Unit = runBlocking {
        val gate = readyLink(links, "A", FakeGatt()).notifications.gate
        TestLog.clear()
        listOf("3D 01 00 02", "3D 01 00 02", "3D 30 00 02", "3D 10", "3D 10", "3D 11", "3D 02", "3D 20").forEach(gate::onManager)
        assertEquals(
            listOf("(3D 01)", "(3D 10)", "(3D 11)", "(3D 02)", "(3D 20)"),
            TestLog.recentEvents().filter { "notifications: the watch" in it }.map { it.takeLast(7) },
        )
    }
}
