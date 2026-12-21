package com.v2ray.ang.ui.main

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class StartupTest {
    private val pending = MainUiState(selectedGuid = "one").beginStart()

    @Test
    fun timeoutAllowsRetryAndLateSuccessClearsMessage() {
        val expired = pending.expireStart("one")
        assertEquals(StartIssue.Timeout, expired.startIssue)
        assertTrue(expired.canRetryStart)
        assertFalse(expired.beginStart().canRetryStart)
        assertNull(expired.beginStart().startIssue)
        assertNull(expired.serviceResult(true).startIssue)
        assertFalse(expired.serviceResult(true).canRetryStart)
    }

    @Test
    fun delayedTimeoutCannotReplaceSuccessOrFollowAnotherProfile() {
        val connected = pending.serviceResult(true)
        assertSame(connected, connected.expireStart("one"))
        val next = pending.withSelection("two").beginStart()
        assertSame(next, next.expireStart("one"))
    }

    @Test
    fun failureSurvivesServiceCleanupButDoesNotFollowSelection() {
        val issue = StartIssue.Failed("error")
        val failed = pending.serviceResult(false, issue).serviceResult(false)
        assertEquals(issue, failed.startIssue)
        assertEquals(issue, failed.withSelection("one").startIssue)
        assertNull(failed.withSelection("two").startIssue)
        assertTrue(failed.canRetryStart)
        assertFalse(failed.withSelection(null).canRetryStart)
    }
}
