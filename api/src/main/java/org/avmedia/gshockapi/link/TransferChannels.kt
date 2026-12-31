package org.avmedia.gshockapi.link

import java.util.UUID
import org.avmedia.gshockapi.casio.CasioConstants
import org.avmedia.gshockapi.casio.ConnectionKeepAlive

/**
 * The notifications of the two data channels of one link (DRSP `0023`, convoy `0024`). They are on from the link's setup.
 * [close] turns them off after a transfer that ended with the full close ([org.avmedia.gshockapi.io.LifeLogEnding.CLOSE_AND_OFF]):
 * convoy first, then DRSP. [open] turns them on before the next transfer: DRSP first, then convoy; it does nothing while they
 * are on. Both run inside a transfer's job, so no other GATT operation of this link runs at the same time.
 */
class TransferChannels internal constructor(
    /** Turn the notifications of one characteristic on and off, on the link's own GATT. */
    private val on: suspend (UUID) -> Boolean,
    private val offNow: suspend (UUID) -> Boolean,
) {
    /** Off, or not known to be on again: the next transfer turns them on. */
    @Volatile var off = false
        private set

    /** A transfer on this link ended with the channels off. */
    @Volatile var closedOnThisLink = false
        private set

    internal fun newLink() {
        off = false
        closedOnThisLink = false
    }

    internal suspend fun open(what: String): Boolean {
        if (!off) return true
        val drsp = on(CasioConstants.CASIO_DATA_REQUEST_CHARACTERISTIC_UUID)
        val convoy = on(CasioConstants.CASIO_CONVOY_CHARACTERISTIC_UUID)
        off = !(drsp && convoy)
        ConnectionKeepAlive.log("Link: transfer channels on for the $what" + if (off) " failed (0023 $drsp, 0024 $convoy)" else "")
        return !off
    }

    internal suspend fun close(what: String): Boolean {
        // First: a job that ends half way leaves them to be turned on by the next transfer.
        off = true
        closedOnThisLink = true
        val convoy = offNow(CasioConstants.CASIO_CONVOY_CHARACTERISTIC_UUID)
        val drsp = offNow(CasioConstants.CASIO_DATA_REQUEST_CHARACTERISTIC_UUID)
        ConnectionKeepAlive.log("Link: transfer channels off after the $what" + if (convoy && drsp) "" else " failed (0024 $convoy, 0023 $drsp)")
        return convoy && drsp
    }
}
