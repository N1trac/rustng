package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem

// Keep the original Android-only build usable without a Rust toolchain.
internal object RustBackend {
    val available = false
    fun parseLink(link: String): ProfileItem? = null
    suspend fun tcpBatch(endpoints: List<Pair<String, Int>>): List<Long>? = null
}
