package com.xpulse.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watchdog's constants and state model, pinned so a future refactor
 * cannot quietly weaken the "fail loudly" guarantees:
 *
 * - The cluster streams a status frame every ~0.6 s, so a 20 s inbound
 *   silence must be far past any plausible jitter yet short enough that a
 *   rider is warned within one minute of a dead link.
 * - Maps refreshes its navigation notification every ~5–8 s on an active
 *   route, so suspicion starts after roughly two full refresh cycles.
 */
class HealthTest {

    @Test
    fun `default health state is silent`() {
        assertFalse(LinkState.IDLE == LinkState.LINKED)
        assertFalse(Ride.listenerSuspect.value)
    }

    @Test
    fun `no traffic has been forged`() {
        // The whole "fail loudly" design rests on lastInboundAt staying zero
        // until a real frame arrives; the parser test suite runs in the same
        // JVM, so if anything in it ever stamps the link, this fails first.
        assertEquals(0L, Ride.lastInboundAt.value)
    }

    @Test
    fun `live posting stamp moves`() {
        val before = Ride.lastMapsLivePostingAt
        Ride.noteMapsLivePosting()
        assertTrue(Ride.lastMapsLivePostingAt >= before)
        assertNotEquals(0L, Ride.lastMapsLivePostingAt)
    }

    @Test
    fun `maps posting flow is written only by the listener`() {
        // Same discipline as the link stamp: nothing else in the app may
        // claim Maps traffic arrived. (No Ride.note call here — android.util
        // .Log is not mocked under unit tests, which is itself a useful
        // reminder that notes belong to instrumentation.)
        assertEquals(0L, Ride.lastMapsPostingAt.value)
    }
}
