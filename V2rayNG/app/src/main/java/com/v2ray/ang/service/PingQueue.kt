package com.v2ray.ang.service

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// Per request, including suspended native calls. Dispatcher thread count alone cannot bound these.
internal suspend fun runPingQueue(guids: List<String>, limit: Int, measure: suspend (String) -> Unit) =
    coroutineScope {
        val cursor = AtomicInteger()
        repeat(minOf(limit, guids.size)) {
            launch {
                while (true) {
                    ensureActive()
                    val guid = guids.getOrNull(cursor.getAndIncrement()) ?: break
                    measure(guid)
                }
            }
        }
    }

internal fun pingParallelism(requested: Int, cores: Int, constrained: Boolean, tcp: Boolean): Int {
    val cap = if (constrained) 4 else maxOf(4, cores * if (tcp) 4 else 2)
    return requested.coerceIn(1, minOf(128, cap))
}

internal fun ProfileItem.tcpTarget(): Pair<String, Int>? {
    if (configType.isComplexType() || configType == EConfigType.HYSTERIA2 ||
        configType == EConfigType.HYSTERIA || configType == EConfigType.WIREGUARD ||
        network?.lowercase() in setOf("quic", "kcp", "mkcp", "udp", "hysteria", "hysteria2") ||
        alpn?.split(',')?.all { it.trim().startsWith("h3", ignoreCase = true) } == true
    ) return null
    val host = server?.takeIf { it.isNotBlank() } ?: return null
    val port = serverPort?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return host to port
}

internal data class TcpReading(val millis: Long, val cached: Boolean = false)

// Only successful TCP readings survive a request. No profile contents are retained.
internal class TcpPingCache(private val now: () -> Long) {
    private data class Entry(val version: Int, val target: Pair<String, Int>, val time: Long, val millis: Long)
    private val byGuid = LinkedHashMap<String, Entry>(256, 0.75f, true)
    private var generation = 0L

    @Synchronized fun networkChanged() {
        generation++
        byGuid.clear()
    }

    @Synchronized fun network(): Long = generation

    @Synchronized fun read(guid: String, version: Int, target: Pair<String, Int>, network: Long, force: Boolean): Long? {
        if (network != generation) return null
        val entry = byGuid[guid] ?: return null
        if (!force && version == entry.version && target == entry.target && now() - entry.time in 0 until 180_000L) return entry.millis
        byGuid.remove(guid)
        return null
    }

    @Synchronized fun put(guid: String, version: Int, target: Pair<String, Int>, network: Long, millis: Long) {
        if (generation != network || millis < 0) return
        byGuid[guid] = Entry(version, target, now(), millis)
        if (byGuid.size > 8192) byGuid.remove(byGuid.keys.first())
    }
}

// This map only lives for one run. A per-profile cache hit never supplies a fresh
// reading to a different profile, even when both share the same socket address.
internal class TcpPingRound(private val cache: TcpPingCache, private val force: Boolean) {
    private data class Key(val network: Long, val target: Pair<String, Int>)
    private val readings = ConcurrentHashMap<Key, CompletableDeferred<Long>>()

    suspend fun measure(guid: String, version: Int, target: Pair<String, Int>, connect: suspend () -> Long): TcpReading {
        val network = cache.network()
        cache.read(guid, version, target, network, force)?.let { return TcpReading(it, true) }
        val pending = CompletableDeferred<Long>()
        val existing = readings.putIfAbsent(Key(network, target), pending)
        val millis = if (existing != null) existing.await() else {
            try {
                connect().also { pending.complete(it) }
            } finally {
                if (!pending.isCompleted) pending.complete(-1L)
            }
        }
        cache.put(guid, version, target, network, millis)
        return TcpReading(millis)
    }
}

internal class PingProgress(private val total: Int, private val start: Long) {
    private var completed = 0
    private var last = start

    fun next(now: Long): String? {
        completed++
        if (completed != 1 && completed < total && now - last < 180) return null
        last = now
        val seconds = ((now - start) * (total - completed) / completed + 999) / 1000
        val progress = "$completed / $total"
        if (seconds == 0L || completed == 1) return progress
        val minutes = seconds / 60
        val rest = (seconds % 60).toString().padStart(2, '0')
        return "$progress · ≈ $minutes:$rest"
    }
}
