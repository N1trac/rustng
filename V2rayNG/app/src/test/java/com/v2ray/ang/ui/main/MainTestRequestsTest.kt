package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.RealPingResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MainTestRequestsTest {
    @Test
    fun delayIsImmediatelyFinalAndOnlyOneMatchingEnrichmentCanFollow() {
        val requests = MainTestRequests()
        val delay = ConnectionTestResult(42)
        val details = delay.copy(country = "GB")
        val first = requests.beginCurrent()
        assertTrue(requests.acceptResult(first, delay))
        assertFalse(requests.isTesting)
        assertFalse(requests.acceptResult(first, delay))
        val next = requests.beginCurrent()
        assertFalse(requests.acceptResult(first, details))
        assertTrue(requests.acceptResult(next, delay))
        assertTrue(requests.acceptResult(next, details))
        assertFalse(requests.acceptResult(next, details))
        val stopped = requests.beginCurrent()
        requests.acceptResult(stopped, delay)
        requests.invalidateCurrent()
        assertFalse(requests.acceptResult(stopped, details))
        val failed = requests.beginCurrent()
        requests.acceptResult(failed, ConnectionTestResult(-1))
        assertFalse(requests.acceptResult(failed, details))
    }

    @Test
    fun skippedProfilesAndTimeoutsAreNeverCountedAsSuccesses() {
        val report = PingReport("g").plus(listOf(
            RealPingResult("a", 0), RealPingResult("b", 50, cached = true),
            RealPingResult("c", -1, timeout = true), RealPingResult("d", -1),
        ))
        assertEquals(PingReport("g", 1, 1, 1, 1, 1), report)
    }

    @Test
    fun timeoutReleasesOnlyItsOwnPingAndRejectsLateResponses() {
        val requests = MainTestRequests()
        val expired = requests.beginCurrent()
        assertTrue(requests.completeCurrent(expired))
        assertFalse(requests.isTesting)
        val retry = requests.beginCurrent()
        assertFalse(requests.completeCurrent(expired))
        assertTrue(requests.completeCurrent(retry))
    }

    @Test
    fun onlyTheLatestCurrentRequestCanFinishOnce() {
        val requests = MainTestRequests()
        assertFalse(requests.isTesting)
        assertFalse(requests.completeCurrent(""))
        val first = requests.beginCurrent()
        val second = requests.beginCurrent()
        assertNotEquals(first, second)
        assertFalse(requests.completeCurrent(first))
        assertTrue(requests.isTesting)
        assertTrue(requests.completeCurrent(second))
        assertFalse(requests.completeCurrent(second))
        assertFalse(requests.isTesting)
    }

    @Test
    fun stopAndRestartInvalidateThePreviousConnectionRequest() {
        val requests = MainTestRequests()
        val stopped = requests.beginCurrent()
        requests.invalidateCurrent()
        assertFalse(requests.completeCurrent(stopped))
        val restarted = requests.beginCurrent()
        assertFalse(requests.completeCurrent(stopped))
        assertTrue(requests.completeCurrent(restarted))
    }

    @Test
    fun bulkCancellationAndReplacementRejectLateCompletionEvenInTheSameGroup() {
        val requests = MainTestRequests()
        val cancelled = requests.beginBulk("group")
        requests.cancelBulk()
        assertNull(requests.completeBulk(cancelled.id))
        val replaced = requests.beginBulk("group")
        val current = requests.beginBulk("group")
        assertNull(requests.completeBulk(replaced.id))
        assertEquals(current, requests.bulk)
        assertEquals(current, requests.completeBulk(current.id))
        assertNull(requests.completeBulk(current.id))
        assertFalse(requests.isTesting)
    }

    @Test
    fun currentResultDoesNotFinishAnIndependentBulkTest() {
        val requests = MainTestRequests()
        val bulk = requests.beginBulk("") // All servers is a valid group ID.
        val current = requests.beginCurrent()
        assertTrue(requests.completeCurrent(current))
        assertTrue(requests.isTesting)
        assertEquals(bulk, requests.completeBulk(bulk.id))
        assertFalse(requests.isTesting)
    }
}
