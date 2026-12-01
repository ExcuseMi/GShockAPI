package org.avmedia.gshockapi.link

import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.MessageDispatcher
import org.avmedia.gshockapi.casio.WatchLink as SingleWatchLink
import org.avmedia.gshockapi.log.TestLog
import org.avmedia.gshockapi.protocols.H5600Protocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * Several watches: the single-watch calls run on the focused link, and a notification goes to the link of the watch
 * that sent it whichever watch is focused.
 */
@Suppress("DEPRECATION")
class FocusedLinkTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(15)

    private val links = testLinks()

    private val kind1 = "0x10 17 62 07 38 85 CD 7F 01 03 0F FF FF FF FF 24 00 00 00"

    @After fun backToSingle() = SingleWatchLink.focus(SingleWatchLink.single)

    @Test fun withOneWatchTheFacadeIsTheFirstLink() {
        assertSame(SingleWatchLink.single, SingleWatchLink.link)
        assertSame(SingleWatchLink.single, SingleWatchLink.receiving())
    }

    @Test fun theSingleWatchCallsFollowTheFocus(): Unit = runBlocking {
        val b = readyLink(links, "B", FakeGatt())
        SingleWatchLink.focus(b)
        assertSame(b, SingleWatchLink.link)
        assertSame(b.api, SingleWatchLink.api)
        assertSame(b.watchInfo, SingleWatchLink.watchInfo)
        SingleWatchLink.focus(SingleWatchLink.single)
        assertSame(SingleWatchLink.single.api, SingleWatchLink.api)
    }

    @Test fun aNotificationOfTheUnfocusedWatchReachesItsOwnLink(): Unit = runBlocking {
        val a = readyLink(links, "A", FakeGatt())
        val b = readyLink(links, "B", FakeGatt())
        SingleWatchLink.focus(b)
        // A's manager delivers A's frame: the single-watch dispatcher routes it to A, not to the focused B.
        SingleWatchLink.deliveringFor(a) { MessageDispatcher.onReceived(kind1, H5600Protocol) }
        assertEquals(1, a.button.getConnectionKind())
        assertEquals(null, b.button.getConnectionKind())
        // Outside a delivery the focused link takes it.
        MessageDispatcher.onReceived(kind1, H5600Protocol)
        assertEquals(1, b.button.getConnectionKind())
    }

    @Test fun aWatchsWorkRunsOnItsOwnLinkInsideItsContext(): Unit = runBlocking {
        val a = readyLink(links, "A", FakeGatt())
        kotlinx.coroutines.withContext(SingleWatchLink.actingOn(a)) {
            assertSame(a, SingleWatchLink.link)
            kotlinx.coroutines.delay(5) // across a suspension too
            assertSame(a.api, SingleWatchLink.api)
            assertSame(a, SingleWatchLink.receiving())
        }
        assertSame("outside it the focused link again", SingleWatchLink.single, SingleWatchLink.link)
    }
}
