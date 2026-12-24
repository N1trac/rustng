package com.v2ray.ang.service

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetworkMonitorTest {
    private val state = UpstreamState<String>()

    @Test
    fun firstAndRepeatedAvailabilityNeedNoReload() {
        assertTrue(state.available("A"))
        assertFalse(state.available("A"))
        assertNull(state.pending)
    }

    @Test
    fun lateLossOfPreviousNetworkDoesNotClearReplacement() {
        state.available("A")
        state.available("B")
        val ticket = requireNotNull(state.pending)
        assertFalse(state.lost("A"))
        assertFalse(state.available("B"))
        assertTrue(state.claim(ticket))
        assertFalse(state.claim(ticket))
    }

    @Test
    fun returningToOriginalNetworkBeforeDebounceDoesNotRestartCore() {
        state.available("A")
        state.available("B")
        val ticket = requireNotNull(state.pending)
        state.available("A")
        assertNull(state.pending)
        assertFalse(state.claim(ticket))
    }

    @Test
    fun lossCancelsPendingChangeAndRecoveryRequestsANewReload() {
        state.available("A")
        state.available("B")
        val ticket = requireNotNull(state.pending)
        assertTrue(state.lost("B"))
        assertFalse(state.lost("B"))
        assertFalse(state.claim(ticket))
        state.available("B")
        assertTrue(state.claim(requireNotNull(state.pending)))
    }

    @Test
    fun onlyLatestNetworkMayReloadAndStoppingInvalidatesIt() {
        state.available("A")
        state.available("B")
        val old = requireNotNull(state.pending)
        state.available("C")
        val latest = requireNotNull(state.pending)
        assertFalse(state.claim(old))
        state.clear()
        state.clear()
        assertFalse(state.claim(latest))
    }
}
