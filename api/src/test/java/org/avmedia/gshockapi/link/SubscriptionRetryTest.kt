package org.avmedia.gshockapi.link

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.log.TestLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** A GATT whose subscriptions fail the first [failFirst] tries per characteristic in [failing]. */
private class FlakySubscribeGatt(
    private val failing: Set<UUID>,
    private val failFirst: Int,
    private val inner: FakeGatt = FakeGatt(),
) : LinkGatt by inner {
    val tries = CopyOnWriteArrayList<UUID>()

    override suspend fun subscribe(characteristic: UUID): Boolean {
        tries += characteristic
        val n = tries.count { it == characteristic }
        return !(characteristic in failing && n <= failFirst)
    }
}

/** A failed subscription is tried once more; one that fails twice is named in the log, not passed over in silence. */
class SubscriptionRetryTest {
    init { TestLog.install() }

    @get:Rule val timeout: Timeout = Timeout.seconds(15)

    private val links = testLinks()
    private val chars = List(3) { UUID(0L, it.toLong()) }

    private suspend fun ready(key: String, gatt: LinkGatt): WatchLink {
        val link = links.open(key, gatt)
        check(link.onGattReady().await().ok)
        return link
    }

    @Test fun aSubscriptionThatFailsOnceIsMadeOnTheSecondTry() = runBlocking {
        val gatt = FlakySubscribeGatt(setOf(chars[1]), failFirst = 1)
        val link = ready("R1", gatt)
        assertEquals(listOf(chars[0], chars[1], chars[1], chars[2]), gatt.tries.toList())
        assertEquals(emptyList<UUID>(), link.failedSubscriptions)
    }

    @Test fun aSubscriptionThatFailsTwiceIsLogged() = runBlocking {
        TestLog.clear()
        val gatt = FlakySubscribeGatt(setOf(chars[2]), failFirst = 2)
        val link = ready("R2", gatt)
        assertEquals(listOf(chars[2]), link.failedSubscriptions)
        assertTrue(TestLog.recentEvents().any { "subscriptions failed twice" in it })
    }
}
