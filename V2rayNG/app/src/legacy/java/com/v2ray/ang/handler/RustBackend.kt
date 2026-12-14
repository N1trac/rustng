package com.v2ray.ang.handler

import android.content.Context
import java.io.File
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.UrlContentRequest
import okhttp3.Headers
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem

// Keep the original Android-only build usable without a Rust toolchain.
internal object RustBackend {
    val available = false
    val proxyRunning = false
    fun startProxy(config: String) = false
    fun stopProxy() = false
    fun proxyTraffic(): List<OutboundTrafficStat>? = null
    suspend fun proxyDelay(url: String): Long? = null
    fun downloadSubscription(
        request: UrlContentRequest, agent: String, headers: Map<String, String>,
        onHeaders: ((Headers) -> Unit)?
    ): String? = null
    fun traffic(payload: String): List<OutboundTrafficStat>? = null
    suspend fun serveTun(fd: Int) = Unit
    fun changeTunnelPort(port: Int): Boolean = false
    suspend fun outboundDelay(config: String, url: String): Long? = null
    suspend fun exitInfo(url: String, port: Int, socks: Boolean, username: String?, password: String?): SpeedtestManager.RemoteEndpointInfo? = null
    fun prepareGeo(context: Context, dir: File) = Unit
    fun routingRules(context: Context, items: List<RulesetItem>): List<V2rayConfig.RoutingBean.RulesBean>? = null
    fun subscriptionDocument(body: String): String? = null
    fun dnsServers(
        rules: List<CoreConfigContext.RoutingDomainRule>,
        remote: List<String>,
        domestic: List<String>
    ): List<V2rayConfig.DnsBean.ServersBean>? = null
    fun parseLink(link: String): ProfileItem? = null
    suspend fun tcpBatch(endpoints: List<Pair<String, Int>>): List<Long>? = null
}
