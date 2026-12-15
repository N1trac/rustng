package com.v2ray.ang.ui.main

import java.util.Locale

internal data class TrafficReading(val time: Long, val rx: Long, val tx: Long)

internal const val HISTORY_SIZE = 30

internal fun recentRates(history: List<Long>, rate: Long?): List<Long> =
    if (rate == null) emptyList() else history.takeLast(HISTORY_SIZE - 1) + rate

// Estimate a pre-existing session from the foreground notification's original timestamp.
internal fun sessionStart(elapsed: Long, wallTime: Long, postedAt: Long?): Long {
    if (postedAt == null || postedAt <= 0L || postedAt > wallTime) return elapsed
    val age = wallTime - postedAt
    return if (age <= elapsed) elapsed - age else elapsed
}

internal data class DashboardStats(
    val seconds: Long = 0,
    val received: Long? = 0,
    val sent: Long? = 0,
    val download: Long? = 0,
    val upload: Long? = 0,
    val downloads: List<Long> = emptyList(),
    val uploads: List<Long> = emptyList(),
) {
    val timer: String get() = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}

// Read-only UI measurements. Never drain Xray counters used by the notification.
internal fun dashboardStats(start: TrafficReading, previous: TrafficReading?, now: TrafficReading): DashboardStats {
    fun delta(value: Long, base: Long): Long? =
        if (base < 0 || value < base) null else value - base

    fun rate(value: Long, base: Long?): Long? {
        if (base == null || previous == null) return null
        val interval = now.time - previous.time
        if (interval <= 0) return null
        return delta(value, base)?.let { (it * 1000.0 / interval).toLong() }
    }

    return DashboardStats(
        seconds = (now.time - start.time).coerceAtLeast(0) / 1000,
        received = delta(now.rx, start.rx),
        sent = delta(now.tx, start.tx),
        download = rate(now.rx, previous?.rx),
        upload = rate(now.tx, previous?.tx)
    )
}
