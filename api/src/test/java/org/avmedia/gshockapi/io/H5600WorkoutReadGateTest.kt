package org.avmedia.gshockapi.io

import org.avmedia.gshockapi.casio.singleSetup
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.avmedia.gshockapi.casio.ConnectionSetup
import org.avmedia.gshockapi.log.TestLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Before: a workout read started before `47 01`, and reads from the after-read path and the
 * button queued behind a running one and started again right after it failed (six tries in 14 minutes).
 */
class H5600WorkoutReadGateTest {
    init { TestLog.install() }

    private val savedSink = H5600WorkoutIO.sink
    private val savedLink = H5600WorkoutIO.link
    private var now = 1_000_000L

    /** Answers the start with the fail reason `03 01` so each read fails at once. */
    private val writes = CopyOnWriteArrayList<String>()

    @Before fun install() {
        singleSetup.reset()
        H5600WorkoutIO.resetBackoff()
        H5600WorkoutIO.clock = { now }
        H5600WorkoutIO.sink = { true }
        H5600WorkoutIO.link = object : WorkoutLink {
            override fun drsp(data: ByteArray) {
                writes += data.joinToString("") { "%02x".format(it) }
            }

            override fun bulk(data: ByteArray) {
                writes += "bulk " + data.joinToString("") { "%02x".format(it) }
                if (data.size == 3 && data.all { it.toInt() == 0 }) H5600WorkoutIO.onDrsp("03 01")
            }
        }
    }

    @After fun restore() {
        H5600WorkoutIO.sink = savedSink
        H5600WorkoutIO.link = savedLink
        H5600WorkoutIO.clock = System::currentTimeMillis
        H5600WorkoutIO.watch = { org.avmedia.gshockapi.WatchInfo.getAddress() }
        H5600WorkoutIO.setupWaitMs = ConnectionSetup.SETUP_WAIT_MS
        H5600WorkoutIO.resetBackoff()
        H5600WorkoutIO.hourlyHold = { null }
        H5600WorkoutIO.appOpen = { false }
        singleSetup.reset()
    }

    /** At night the app holds the hourly look back: a LifeLog read without flagged workouts starts no workout read, one line says so. */
    @Test fun theHourlyLookWaitsWhileTheAppHoldsItButFlaggedWorkoutsAreRead() = runBlocking {
        H5600WorkoutIO.watch = { "CC:CC:CC:CC:CC:03" }
        H5600WorkoutIO.hourlyHold = { "quiet night" }
        // The flagged read below ends at once without 47 01, so nothing runs on into the next test.
        H5600WorkoutIO.setupWaitMs = 50L
        val noFlag = byteArrayOf(0x28, 6, 0x17, 0, 0, 0xFA.toByte(), 0, 0, 4, 0)
        val before = TestLog.recentEvents().size
        H5600WorkoutIO.afterRead(noFlag, now)
        H5600WorkoutIO.afterRead(noFlag, now + 60_000)
        delay(200)
        val lines = TestLog.recentEvents().drop(before)
        assertEquals(lines.toString(), 1, lines.count { it.contains("look without the flag held back (quiet night, index 6 is 0)") })
        assertTrue(lines.toString(), lines.none { it.contains("Workout read asked") })
        val flagged = noFlag.copyOf().also { it[WorkoutReadTrigger.FLAG_POSITION] = 1 }
        H5600WorkoutIO.afterRead(flagged, now + 120_000)
        delay(400)
        assertTrue(TestLog.recentEvents().drop(before).any { it.contains("Workout read after the LifeLog read: 0x28 index 6 is 1") })
    }

    /**
     * Without the flag a read looks for workouts three times a day, and once an hour while the app is open. Field: 196
     * hourly looks in 18 days found nothing, 15 s each at the short interval.
     */
    @Test fun withoutTheFlagALookComesEveryEightHoursAndHourlyWhileTheAppIsOpen() = runBlocking {
        H5600WorkoutIO.watch = { "CC:CC:CC:CC:CC:04" }
        H5600WorkoutIO.setupWaitMs = 50L
        val noFlag = byteArrayOf(0x28, 6, 0x17, 0, 0, 0xFA.toByte(), 0, 0, 4, 0)
        val last = now
        H5600WorkoutIO.lookedAt(last)
        val hour = 3_600_000L
        fun looksAfter(at: Long): Int {
            val before = TestLog.recentEvents().size
            H5600WorkoutIO.afterRead(noFlag, at)
            return TestLog.recentEvents().drop(before).count { it.contains("look without the flag (index 6 is 0") }
        }
        assertEquals("an hour later, the app not open: no look", 0, looksAfter(last + hour + 1))
        assertEquals("seven hours later: no look", 0, looksAfter(last + 7 * hour))
        H5600WorkoutIO.appOpen = { true }
        assertEquals("not within the hour, open or not", 0, looksAfter(last + hour - 1))
        assertEquals("the app is open and the last look over an hour ago", 1, looksAfter(last + hour + 1))
        H5600WorkoutIO.appOpen = { false }
        delay(300)
        assertEquals("eight hours later", 1, looksAfter(last + 8 * hour))
        delay(300)
    }

    /** Opening the app or the Workouts page looks at once when the last look is over ten minutes old; in the app's hold (the quiet night) only the page does. */
    @Test fun openingTheAppOrTheWorkoutsPageLooksAtOnce() = runBlocking {
        H5600WorkoutIO.watch = { "CC:CC:CC:CC:CC:05" }
        H5600WorkoutIO.setupWaitMs = 50L
        val last = now
        H5600WorkoutIO.lookedAt(last)
        val min = 60_000L
        fun lines(block: () -> Boolean): Pair<Boolean, List<String>> {
            val before = TestLog.recentEvents().size
            val started = block()
            return started to TestLog.recentEvents().drop(before)
        }
        assertEquals("five minutes after the last look: none", false, lines { H5600WorkoutIO.opened(page = true, nowMs = last + 5 * min) }.first)
        val (app, said) = lines { H5600WorkoutIO.opened(page = false, nowMs = last + 11 * min) }
        assertTrue(said.toString(), app && said.any { it.contains("look without the flag (the app was opened, the last one over 10 min ago)") })
        delay(300)
        H5600WorkoutIO.lookedAt(last)
        H5600WorkoutIO.hourlyHold = { "quiet night" }
        val (held, why) = lines { H5600WorkoutIO.opened(page = false, nowMs = last + 11 * min) }
        assertTrue(why.toString(), !held && why.any { it.contains("held back (quiet night, the app was opened)") } && why.none { it.contains("Workout read asked") })
        val (page, words) = lines { H5600WorkoutIO.opened(page = true, nowMs = last + 11 * min) }
        assertTrue(words.toString(), page && words.any { it.contains("look without the flag (the Workouts page was opened") })
        delay(300)
    }

    @Test fun noWorkoutRequestBeforeTheWatchSentItsSetupDone() = runBlocking {
        H5600WorkoutIO.setupWaitMs = 10_000L
        val read = async(Dispatchers.IO) { H5600WorkoutIO.download() }
        delay(400)
        assertTrue(writes.toString(), writes.isEmpty())
        assertTrue(TestLog.recentEvents().any { it.contains("Workout read waits for 47 01") })
        singleSetup.onWatchSetupDone()
        val result = withTimeoutOrNull(15_000) { read.await() }
        assertNotNull(result)
        assertEquals("001c0000000000000000", writes.first())
    }

    /**
     * A watch in a measurement or exercise screen: the setup's flagged read and any automatic one are not started (no
     * frame goes out) and are handed to the app for when the watch frees; the button goes through.
     */
    @Test fun noAutomaticWorkoutReadWhileTheWatchMeasures() = runBlocking {
        val left = CopyOnWriteArrayList<String>()
        WatchQuiet.busy = { true }
        WatchQuiet.left = { _, what -> left += what }
        try {
            assertNull(H5600WorkoutIO.download(userAsked = false))
            H5600WorkoutIO.onSetupDone(listOf(0x28, 6, 0x17, 0, 0, 0xFA, 0, 1, 4, 0))
            delay(300)
            assertTrue(writes.toString(), writes.isEmpty())
            assertEquals(listOf(WatchQuiet.WORKOUTS, WatchQuiet.WORKOUTS), left.toList())
            assertTrue(TestLog.recentEvents().any { it.contains("Workout read not started: the watch is in a measurement or exercise screen") })
            // The button goes through.
            H5600WorkoutIO.setupWaitMs = 50L
            H5600WorkoutIO.download(userAsked = true)
            assertEquals(2, left.size)
        } finally {
            WatchQuiet.busy = { false }
            WatchQuiet.left = { _, _ -> }
        }
    }

    /** Every back-off is per watch. A failed read on one watch never holds back another watch's read. */
    @Test fun theBackOffAfterAFailureIsTheFailedWatchsOnly() = runBlocking {
        var watch = "AA:AA:AA:AA:AA:01"
        H5600WorkoutIO.watch = { watch }
        singleSetup.onWatchSetupDone()
        assertTrue(H5600WorkoutIO.download()!!.error!!.contains("fail reason 1"))
        watch = "BB:BB:BB:BB:BB:02"
        writes.clear()
        assertNotNull("another watch reads at once", H5600WorkoutIO.download())
        assertTrue(writes.isNotEmpty())
        watch = "AA:AA:AA:AA:AA:01"
        writes.clear()
        assertNull("the failed watch still waits", H5600WorkoutIO.download())
        assertTrue(writes.toString(), writes.isEmpty())
    }

    @Test fun afterAFailureAutomaticReadsWaitTenMinutesButTheButtonReads() = runBlocking {
        singleSetup.onWatchSetupDone()
        assertTrue(H5600WorkoutIO.download()!!.error!!.contains("fail reason 1"))
        writes.clear()
        assertNull(H5600WorkoutIO.download())
        assertTrue(writes.toString(), writes.isEmpty())
        assertTrue(TestLog.recentEvents().any { it.contains("next automatic try in 10 min") })

        assertNotNull(H5600WorkoutIO.download(userAsked = true))
        assertEquals("001c0000000000000000", writes.first())

        writes.clear()
        now += H5600WorkoutIO.RETRY_AFTER_FAIL_MS + 1
        assertNotNull(H5600WorkoutIO.download())
        assertTrue(writes.isNotEmpty())
    }

    @Test fun aSecondAutomaticReadIsNotQueuedBehindAWaitingOne() = runBlocking {
        singleSetup.onWatchSetupDone()
        val release = holdTheLink()
        val first = async(Dispatchers.IO) { H5600WorkoutIO.download() }
        delay(300)
        // Bounded: queued behind the job that holds the link it would wait for ever (that was the failure).
        assertNull(withTimeoutOrNull(2_000) { H5600WorkoutIO.download() })
        assertTrue(TestLog.recentEvents().any { it.contains("one is already running or waiting") })
        release.complete(Unit)
        assertNotNull(withTimeoutOrNull(15_000) { first.await() })
        // One read: its start and the one repeat after `03 01`; no second read behind it.
        assertEquals(2, writes.count { it == "001c0000000000000000" })
    }
}
