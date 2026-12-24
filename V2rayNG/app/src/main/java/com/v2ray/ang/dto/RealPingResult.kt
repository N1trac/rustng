package com.v2ray.ang.dto

import java.io.Serializable

/** One persisted delay-test result delivered from the task process to the UI. */
data class RealPingResult(
    val guid: String,
    val delayMillis: Long,
    val cached: Boolean = false,
    val timeout: Boolean = false,
) : Serializable

/** Bounded IPC packet. The first result is delivered immediately. */
data class RealPingPacket(val results: List<RealPingResult>) : Serializable
