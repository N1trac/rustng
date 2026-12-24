package com.v2ray.ang.service

import com.google.gson.Gson
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.enums.EConfigType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PingQueueTest {
    @Test
    fun availableLanesKeepMovingAndEveryGuidIsAccountedFor() = runBlocking {
        val guids = List(4132) { it.toString() }
        val completed = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        var concurrent = 0
        var peak = 0
        withTimeout(5000) {
            runPingQueue(guids, 2) { guid ->
                peak = maxOf(peak, ++concurrent)
                if (guid == "0") gate.await()
                if (guid == "4131") gate.complete(Unit)
                completed.add(guid)
                concurrent--
            }
        }
        assertEquals(2, peak)
        assertEquals("0", completed.last())
        assertEquals(guids.size, completed.size)
        assertEquals(guids.toSet(), completed.toSet())
    }

    @Test
    fun cancellationStopsClaimingWorkAndAllowsRetry() = runBlocking {
        var attempts = 0
        val started = CompletableDeferred<Unit>()
        val guids = listOf("1", "2", "3")
        val job = launch {
            runPingQueue(guids, 1) {
                attempts++
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancelAndJoin()
        assertEquals(1, attempts)
        runPingQueue(guids, 1) { attempts++ }
        assertEquals(4, attempts)
    }

    @Test
    fun onlyTcpIsSharedAndOnlyFreshSuccessesAreCached() = runBlocking {
        var now = 0L
        var calls = 0
        val cache = TcpPingCache { now }
        val address = "example.invalid" to 443
        val first = TcpPingRound(cache, false)
        val results = mutableMapOf<String, TcpReading>()
        runPingQueue(listOf("a", "b", "c"), 3) { guid ->
            results[guid] = first.measure(guid, 1, address) {
                calls++
                kotlinx.coroutines.yield()
                42L
            }
        }
        assertEquals(1, calls)
        assertEquals(3, results.size)
        assertTrue(results.values.all { it == TcpReading(42) })
        assertEquals(12L, first.measure("d", 1, address.first to 80) { 12L }.millis)
        assertNull(cache.read("c", 1, "other" to 443, cache.network(), false))
        val second = TcpPingRound(cache, false)
        assertTrue(second.measure("a", 1, address) { error("cache missed") }.cached)
        assertEquals(TcpReading(22), second.measure("b", 2, address) { 22L })
        assertEquals(TcpReading(-2), TcpPingRound(cache, true).measure("a", 1, address) { -2L })
        assertNull(cache.read("a", 1, address, cache.network(), false))
        now = 180000
        assertNull(cache.read("b", 2, address, cache.network(), false))
        val old = cache.network()
        cache.networkChanged()
        cache.put("x", 1, address, old, 60L)
        assertNull(cache.read("x", 1, address, cache.network(), false))
        assertEquals(TcpReading(99), second.measure("b", 2, address) { 99L })
    }

    @Test
    fun skipNonTcpProtocolsAndRespectDeviceAndUserLimits() {
        val profile = ProfileItem(configType = EConfigType.VLESS, server = "host", serverPort = "443")
        assertEquals("host" to 443, profile.tcpTarget())
        for (type in listOf(EConfigType.CUSTOM, EConfigType.HYSTERIA2, EConfigType.WIREGUARD, EConfigType.PROXYCHAIN)) {
            assertNull(profile.copy(configType = type).tcpTarget())
        }
        assertNull(profile.copy(network = "kcp").tcpTarget())
        assertNull(profile.copy(alpn = "h3,h3-29").tcpTarget())
        assertNull(profile.copy(serverPort = "65536").tcpTarget())
        assertEquals(1, pingParallelism(1, 8, false, true))
        assertEquals(4, pingParallelism(16, 8, true, true))
        assertEquals(32, pingParallelism(64, 8, false, true))
        assertEquals(16, pingParallelism(64, 8, false, false))
    }

    @Test
    fun firstAndFinalProgressAreImmediate() {
        val progress = PingProgress(4, 0)
        assertEquals("1 / 4", progress.next(10))
        assertNull(progress.next(30))
        assertEquals("3 / 4 · ≈ 0:01", progress.next(300))
        assertEquals("4 / 4", progress.next(301))
    }

    @Test
    fun oldAffiliationIsNotMarkedAsCached() {
        val old = Gson().fromJson("""{"testDelayMillis":83}""", ServerAffiliationInfo::class.java)
        assertEquals(83L, old.testDelayMillis)
        assertFalse(old.delayCached)
    }
}
