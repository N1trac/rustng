package com.v2ray.ang.ui.main

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DashboardStatsTest {
    private val start = TrafficReading(1000, 100, 200)

    @Test
    fun historyRetainsIdleReadingsAndClearsAfterCounterReset() {
        val samples = (1L..31L).fold(emptyList<Long>()) { history, rate -> recentRates(history, rate) }
        assertEquals((2L..31L).toList(), samples)
        assertEquals(0L, recentRates(samples, 0).last())
        assertEquals(emptyList<Long>(), recentRates(samples, null))
    }

    @Test
    fun sessionTimeIgnoresMissingFutureOrPreBootNotifications() {
        assertEquals(400L, sessionStart(1000, 5000, 4400))
        assertEquals(1000L, sessionStart(1000, 5000, null))
        assertEquals(1000L, sessionStart(1000, 5000, 5100))
        assertEquals(1000L, sessionStart(1000, 5000, 2000))
        assertEquals(1000L, sessionStart(1000, 5000, 0))
    }

    @Test
    fun firstReadingDoesNotInventSpeed() {
        val stats = dashboardStats(start, null, start)
        assertEquals("00:00:00", stats.timer)
        assertEquals(0L, stats.received)
        assertEquals(0L, stats.sent)
        assertNull(stats.download)
        assertNull(stats.upload)
    }

    @Test
    fun sessionAndSampleUseDifferentIntervals() {
        val now = TrafficReading(3662000, 4200, 6600)
        val stats = dashboardStats(start, TrafficReading(now.time - 2000, 4000, 5600), now)
        assertEquals("01:01:01", stats.timer)
        assertEquals(4100L, stats.received)
        assertEquals(6400L, stats.sent)
        assertEquals(100L, stats.download)
        assertEquals(500L, stats.upload)
    }

    @Test
    fun unsupportedCountersAndResetsAreUnavailable() {
        val stats = dashboardStats(start, start, TrafficReading(900, -1, 150))
        assertEquals(0L, stats.seconds)
        assertNull(stats.received)
        assertNull(stats.sent)
        assertNull(stats.download)
        assertNull(stats.upload)
        assertNull(dashboardStats(start, start, TrafficReading(2000, 1, 2)).upload)
    }
}
