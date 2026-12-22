package com.v2ray.ang.handler

import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationSpeedTest {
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
