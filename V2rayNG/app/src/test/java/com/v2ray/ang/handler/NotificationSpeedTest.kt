package com.v2ray.ang.handler

import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationSpeedTest {
    @Test
    fun screenOffReloadAndDuplicateStartCannotCreatePollers() {
        assertFalse(shouldPollSpeed(interactive = false, polling = false, enabled = true))
        assertFalse(shouldPollSpeed(interactive = true, polling = true, enabled = true))
        assertFalse(shouldPollSpeed(interactive = true, polling = false, enabled = false))
        assertTrue(shouldPollSpeed(interactive = true, polling = false, enabled = true))
    }

    @Test
    fun idlePollingIsBoundedAndTrafficRestoresTheBaseRate() {
        assertEquals(3000L, speedInterval(2))
        assertEquals(6000L, speedInterval(3))
        assertEquals(6000L, speedInterval(9))
        assertEquals(12000L, speedInterval(10))
        assertEquals(12000L, speedInterval(Int.MAX_VALUE))
        assertEquals(3000L, speedInterval(0))
    }

    @Test
    fun onlyTheActiveSubscriptionMayPublishATrafficSample() {
        val old = Job()
        val current = Job()
        assertTrue(ownsSpeedSample(current, current))
        assertFalse(ownsSpeedSample(old, current))
        assertFalse(ownsSpeedSample(old, null))
        old.cancel()
        assertFalse(ownsSpeedSample(old, old))
        current.cancel()
    }
}
