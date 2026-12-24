package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.RealPingResult
import java.util.UUID

/** Main-thread request ownership; a late reply must not complete a newer test. */
internal class MainTestRequests {
    data class Bulk(val id: String, val groupId: String)

    private var current: String? = null
    private var awaitingIp: String? = null
    var bulk: Bulk? = null
        private set
    val isTesting: Boolean get() = current != null || bulk != null

    fun beginCurrent(): String = UUID.randomUUID().toString().also {
        awaitingIp = null
        current = it
    }

    fun acceptResult(id: String, result: ConnectionTestResult): Boolean {
        val hasEndpoint = result.ipAddress != null || result.country != null
        if (completeCurrent(id)) {
            if (result.delayMillis >= 0 && !hasEndpoint) awaitingIp = id
            return true
        }
        if (id != awaitingIp || !hasEndpoint || result.delayMillis < 0) return false
        awaitingIp = null
        return true
    }

    fun completeCurrent(id: String): Boolean {
        if (id != current) return false
        current = null
        return true
    }

    fun invalidateCurrent() {
        awaitingIp = null
        current = null
    }

    fun beginBulk(groupId: String): Bulk = Bulk(UUID.randomUUID().toString(), groupId).also { bulk = it }

    fun completeBulk(id: String): Bulk? {
        val request = bulk?.takeIf { it.id == id } ?: return null
        bulk = null
        return request
    }

    fun cancelBulk() {
        bulk = null
    }
}

// Counts are per GUID, including duplicates. Cached results are a subset of successes.
data class PingReport(
    val groupId: String,
    val success: Int = 0,
    val failed: Int = 0,
    val timeout: Int = 0,
    val skipped: Int = 0,
    val cached: Int = 0,
) {
    fun plus(results: List<RealPingResult>) = copy(
        success = success + results.count { it.delayMillis > 0 },
        failed = failed + results.count { it.delayMillis < 0 && !it.timeout },
        timeout = timeout + results.count { it.timeout },
        skipped = skipped + results.count { it.delayMillis == 0L },
        cached = cached + results.count { it.cached },
    )
}
