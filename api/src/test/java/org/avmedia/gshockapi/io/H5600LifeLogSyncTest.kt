package org.avmedia.gshockapi.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class H5600LifeLogSyncTest {
    private val end = byteArrayOf(0x04, 0x2E, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())

    private fun inTransfer(ending: LifeLogEnding): H5600LifeLogSync {
        val sync = H5600LifeLogSync(ending)
        sync.start()
        sync.onMessage(H5600Channel.CONVOY, byteArrayOf(0, 0, 0))
        sync.onMessage(H5600Channel.CONVOY, byteArrayOf(4, 0))
        sync.onMessage(H5600Channel.CONVOY, byteArrayOf(4, 0))
        sync.onMessage(H5600Channel.CONVOY, ByteArray(9) { 0x06.toByte() })
        sync.onMessage(H5600Channel.CONVOY, ByteArray(9) { 0x06.toByte() })
        assertTrue(sync.isTransferring)
        return sync
    }

    /** From 0.1.213 the END echo again: with the close sequence no second read on the same link got data. */
    @Test fun theDefaultEndingIsTheEndEcho() {
        assertEquals(LifeLogEnding.ECHO, H5600LifeLogSync.ENDING)
        assertEquals(LifeLogEnding.ECHO, H5600LifeLogSync().ending)
    }

    @Test fun aFailedAttemptSendsNothingWithTheEchoEndingAndAbortsOnlyAtTheLastWithTheCloseEnding() {
        assertEquals(FailedAttemptEnd.NOTHING, H5600LifeLogSync.failedAttemptEnd(LifeLogEnding.ECHO, retryFollows = true))
        assertEquals(FailedAttemptEnd.NOTHING, H5600LifeLogSync.failedAttemptEnd(LifeLogEnding.ECHO, retryFollows = false))
        assertEquals(FailedAttemptEnd.NOTHING, H5600LifeLogSync.failedAttemptEnd(LifeLogEnding.CLOSE, retryFollows = true))
        assertEquals(FailedAttemptEnd.ABORT_AND_CLOSE, H5600LifeLogSync.failedAttemptEnd(LifeLogEnding.CLOSE, retryFollows = false))
    }

    @Test fun withTheCloseEndingEndIsNotEchoed() {
        val sync = inTransfer(LifeLogEnding.CLOSE)
        assertFalse(sync.isFinished)
        val writes = sync.onMessage(H5600Channel.DRSP, end)
        assertTrue(sync.isFinished)
        assertEquals(emptyList<H5600Write>(), writes)
        assertTrue("the fallback echoes the same END", sync.endEcho()!!.data.contentEquals(end))
    }

    @Test fun withTheEchoEndingEndIsEchoed() {
        val sync = inTransfer(LifeLogEnding.ECHO)
        val writes = sync.onMessage(H5600Channel.DRSP, end)
        assertTrue(sync.isFinished)
        assertEquals(1, writes.size)
        assertTrue(writes.single().data.contentEquals(end))
    }

    /** Fragments get no answer; the block end is echoed and its ack follows only after that write. */
    @Test fun theBlockAckFollowsTheEchoOfTheBlockEnd() {
        val sync = inTransfer(LifeLogEnding.CLOSE)
        assertEquals(emptyList<H5600Write>(), sync.onMessage(H5600Channel.CONVOY, ByteArray(20).also { it[0] = 0x05 }))
        val blockEnd = byteArrayOf(0x07, 0x2E, 0x00, 0x14, 0x00, 0x00)
        val writes = sync.onMessage(H5600Channel.DRSP, blockEnd)
        assertEquals(2, writes.size)
        assertEquals(H5600Channel.DRSP, writes[0].channel)
        assertTrue(writes[0].data.contentEquals(blockEnd))
        assertFalse(writes[0].afterWritten)
        assertEquals(H5600Channel.CONVOY, writes[1].channel)
        assertTrue(writes[1].data.contentEquals(ByteArray(15).also { it[0] = 0x07 }))
        assertTrue("the ack waits for the echo's write result", writes[1].afterWritten)
    }

    @Test fun theWatchsOwnConvoySevenAndTheCloseRepliesGoToTheConvoy() {
        assertEquals(H5600Channel.CONVOY, H5600LifeLogSync.channelOf(byteArrayOf(0x07, 0x00, 0x00)))
        assertEquals(H5600Channel.CONVOY, H5600LifeLogSync.channelOf(byteArrayOf(0x04, 0x01, 0x30)))
        assertEquals(H5600Channel.DRSP, H5600LifeLogSync.channelOf(byteArrayOf(0x07, 0x2E, 0x00, 0x14, 0, 0)))
    }
}
