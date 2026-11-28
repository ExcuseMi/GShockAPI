package org.avmedia.gshockapi.link

import java.util.concurrent.CopyOnWriteArrayList
import org.avmedia.gshockapi.casio.WatchChannel
import org.junit.Assert.assertEquals
import org.junit.Test

/** The link at the points of a transfer: logged only, the watch sets the interval itself. */
class TransferLinkSpeedTest {
    private class Radio(val interval: Double?, val latency: Int?) : LinkGatt {
        override suspend fun write(channel: WatchChannel, frame: ByteArray): Boolean = true

        override fun connectionIntervalMs(): Double? = interval

        override fun connectionLatency(): Int? = latency
    }

    private val lines = CopyOnWriteArrayList<String>()

    @Test fun theLinkIsLoggedWithItsLatency() {
        TransferLinkSpeed({ Radio(390.0, 4) }, log = { lines += it }).note("LifeLog transfer")
        assertEquals(listOf("Link at the LifeLog transfer: 390 ms, latency 4"), lines.toList())
    }

    @Test fun aLinkWithoutAReportSaysSo() {
        TransferLinkSpeed({ Radio(null, null) }, log = { lines += it }).note("LifeLog transfer")
        assertEquals(listOf("Link at the LifeLog transfer: interval unknown"), lines.toList())
    }
}
