package org.avmedia.gshockapi.link

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.avmedia.gshockapi.AppNotification
import org.avmedia.gshockapi.NotificationType
import org.avmedia.gshockapi.casio.NotificationFrameLog
import org.avmedia.gshockapi.casio.NotificationSender.Outcome
import org.avmedia.gshockapi.log.TestLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * An ordinary text goes to an H5600 only once the connection setup of its link is over: one went out on a link whose
 * setup was held for a busy watch. A call or a buzz sent as one does not wait.
 */
class TextWaitsForSetupTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val links = testLinks()

    @After fun tearDown() {
        NotificationFrameLog.on = false
        // Ends each link's setup hold: its backstop would write into the shared log of a later test, 60 s on.
        links.all().forEach { it.onGattLost() }
    }

    private suspend fun h5600(key: String, gatt: FakeGatt) = readyLink(links, key, gatt).also {
        it.watchInfo.setNameAndModel("CASIO DW-H5600")
        it.notifications.gate.onCondition("0x28 05 20 00 00 FA 00 00 00 00")
        it.connection.setup.reset()
    }

    private fun n(id: Int, type: NotificationType = NotificationType.MESSAGE) =
        AppNotification(type, "20261201T090000", "App", "Sender", "Words", id = id)

    /** The ids of the frames written, a delete as minus the id. */
    private fun ids(gatt: FakeGatt) = gatt.writes().map { w -> w.split(' ').drop(1).map { it.toInt(16) xor 0xFF } }
        .filter { it.size > 20 }.map { if (it[4] == 2) -it[0] else it[0] }

    @Test fun anOrdinaryTextWaitsForTheSetupAndACallDoesNot(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = h5600("W1", gatt)
        val ordinary = async(kotlinx.coroutines.Dispatchers.Default) { link.api.sendAppNotificationAndWait(n(1)) }
        delay(50)
        assertFalse(link.api.setupOver)
        assertEquals(Outcome.SENT, withTimeout(3_000) { link.api.sendAppNotificationAndWait(n(2, NotificationType.PHONE_CALL)) })
        assertEquals(Outcome.SENT, withTimeout(3_000) { link.api.deleteAppNotification(2) })
        delay(300)
        assertFalse(ordinary.isCompleted)
        assertEquals(listOf(2, -2), ids(gatt))
        link.connection.setup.onWatchSetupDone()
        assertTrue(link.api.setupOver)
        assertEquals(Outcome.SENT, withTimeout(3_000) { ordinary.await() })
        assertEquals(listOf(2, -2, 1), ids(gatt))
    }

    /** Messages put back wait too, and one given up while it waits is never written. */
    @Test fun aTurnWaitsForTheSetupAndACancelledTextIsGone(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = h5600("W2", gatt)
        val turn = async(kotlinx.coroutines.Dispatchers.Default) { link.api.notificationTurn { it.put(n(1), deleteFirst = false) } }
        delay(50)
        val cancelled = async(kotlinx.coroutines.Dispatchers.Default) { link.api.sendAppNotificationAndWait(n(3)) }
        delay(250)
        assertEquals(emptyList<Int>(), ids(gatt))
        cancelled.cancel()
        link.connection.setup.onWatchSetupDone()
        assertEquals(Outcome.SENT, withTimeout(3_000) { turn.await() })
        delay(300)
        assertEquals(listOf(1), ids(gatt))
    }

    /** One handed over between two links: not at once on the next one, but after that one's setup. */
    @Test fun aTextOfADroppedLinkWaitsForTheSetupOfTheNextOne(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = h5600("W3", gatt)
        link.connection.setup.onWatchSetupDone()
        link.onGattLost()
        val text = async(kotlinx.coroutines.Dispatchers.Default) { link.api.sendAppNotificationAndWait(n(1)) }
        delay(50)
        link.connection.setup.reset()
        link.onGattReady().await()
        delay(300)
        assertEquals(emptyList<Int>(), ids(gatt))
        link.connection.setup.onWatchSetupDone()
        assertEquals(Outcome.SENT, withTimeout(3_000) { text.await() })
        assertEquals(listOf(1), ids(gatt))
    }

    /** A setup with no end does not keep a text for ever; without a link it is dropped, as a write that found none. */
    @Test fun theWaitHasALimit(): Unit = runBlocking {
        val gatt = FakeGatt()
        val link = h5600("W4", gatt)
        val sender = link.notifications.sender
        sender.setupLimitMs = 400
        val start = System.nanoTime()
        assertEquals(Outcome.SENT, withTimeout(3_000) { link.api.sendAppNotificationAndWait(n(1)) })
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 300)
        link.onGattLost()
        sender.linkWaitMs = 200
        assertEquals(Outcome.HELD_TOO_LONG, withTimeout(3_000) { link.api.sendAppNotificationAndWait(n(2)) })
        assertEquals(listOf(1), ids(gatt))
    }

    /** The log of a testing build has the frame without its words; another build has none of it. */
    @Test fun theFrameIsLoggedWithoutItsWordsOnlyWhenAsked(): Unit = runBlocking {
        val link = h5600("W5", FakeGatt())
        link.connection.setup.onWatchSetupDone()
        TestLog.clear()
        link.api.sendAppNotificationAndWait(n(1))
        assertTrue(TestLog.recentEvents().toString(), TestLog.recentEvents().none { it.contains("; frame ") })
        NotificationFrameLog.on = true
        link.api.sendAppNotificationAndWait(n(1))
        val line = TestLog.recentEvents().single { it.contains("; frame ") }
        assertTrue(line, line.contains("; frame 01 00 00 00 00 ") && line.contains(" 03 00 <3> 06 00 <6> ") && line.contains("; writes of "))
        assertFalse(line, listOf("App", "Sender", "Words", "41 70 70").any { it in line })
    }
}
