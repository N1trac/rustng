package com.v2ray.ang.handler

import android.content.Context
import android.os.Process
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.rustcore.fetchSubscription
import com.v2ray.ang.rustcore.ProxyCore
import com.v2ray.ang.rustcore.startProxyCore
import okhttp3.Headers
import java.io.IOException
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.VmessQRCode
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.fmt.FmtBase
import com.v2ray.ang.fmt.VmessFmt
import com.v2ray.ang.rustcore.BridgeException
import com.v2ray.ang.rustcore.ProbeResult
import com.v2ray.ang.rustcore.ProbeTarget
import com.v2ray.ang.rustcore.TrafficMeter
import com.v2ray.ang.rustcore.TunnelControl
import com.v2ray.ang.rustcore.TunnelOptions
import com.v2ray.ang.rustcore.runTunnel
import com.v2ray.ang.rustcore.compileRoutingRules
import com.v2ray.ang.rustcore.decodeSubscription
import com.v2ray.ang.rustcore.fetchExitInfo
import com.v2ray.ang.rustcore.missingGeoTags
import com.v2ray.ang.rustcore.prepareGeoIndex
import com.v2ray.ang.rustcore.parseProfile
import com.v2ray.ang.rustcore.pingProfiles
import com.v2ray.ang.rustcore.planDns
import com.v2ray.ang.rustcore.probeOutbound
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.io.File
import java.util.concurrent.atomic.AtomicReference

internal object RustBackend : FmtBase() {
    val available by lazy { Process.is64Bit() }

    fun downloadSubscription(
        request: UrlContentRequest, agent: String, headers: Map<String, String>,
        onHeaders: ((Headers) -> Unit)?
    ): String? {
        if (!available || request.httpPort !in 0..65535 || request.timeout <= 0) return null
        val result = try {
            fetchSubscription(
                request.url ?: return null, agent, headers, request.httpPort.toUShort(),
                request.proxyUsername, request.proxyPassword, request.timeout.toUInt()
            )
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Rust subscription client unavailable", error)
            return null
        } ?: throw IOException("HTTPS subscription request failed")
        onHeaders?.invoke(Headers.Builder().apply {
            result.metadata.forEach { (name, value) -> add(name, value) }
        }.build())
        return result.body
    }

    private val meter by lazy { TrafficMeter() }

    private class Session(val core: ProxyCore, val config: String)
    @Volatile private var session: Session? = null
    val proxyRunning: Boolean get() = session != null

    @Synchronized
    fun startProxy(config: String): Boolean {
        if (!available || session != null) return false
        return try {
            val core = startProxyCore(config) ?: return false
            session = Session(core, config)
            true
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Rust proxy unavailable", error)
            false
        }
    }

    @Synchronized
    fun stopProxy(): Boolean {
        val active = session ?: return false
        session = null
        active.core.use {
            check(it.shutdown()) { "Rust proxy shutdown timed out" }
        }
        return true
    }

    @Synchronized
    fun proxyTraffic(): List<OutboundTrafficStat>? {
        val sample = session?.core?.sample() ?: return null
        return listOf(
            OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.UPLINK, sample.proxyTx.toLong()),
            OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, sample.proxyRx.toLong())
        )
    }

    suspend fun proxyDelay(url: String): Long? {
        val active = session ?: return null
        return outboundDelay(active.config, url) ?: -1L
    }

    fun traffic(payload: String): List<OutboundTrafficStat>? {
        if (!available) return null
        return try {
            meter.ingest(payload)
            val sample = meter.drain()
            listOf(
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.UPLINK, sample.proxyTx.toLong()),
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, sample.proxyRx.toLong()),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.UPLINK, sample.directTx.toLong()),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, sample.directRx.toLong())
            )
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Rust traffic meter unavailable", error)
            null
        }
    }

    private val activeTunnel = AtomicReference<TunnelControl?>()

    fun changeTunnelPort(port: Int): Boolean {
        if (port !in 0..65535) return false
        val control = activeTunnel.get() ?: return false
        return try {
            control.changePort(port.toUShort()) && activeTunnel.get() === control
        } catch (_: IllegalStateException) {
            false
        }
    }

    suspend fun serveTun(fd: Int) {
        val port = SettingsManager.getSocksPort()
        val mtu = SettingsManager.getVpnMtu()
        require(port in 1..65535 && mtu in 576..65535)
        val limits = MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT)
            .orEmpty().split(',').map { it.trim().toUIntOrNull()?.takeIf { seconds -> seconds > 0u } }
        val options = TunnelOptions(
            port.toUShort(), mtu.toUShort(), SettingsManager.getSocksUsername(), SettingsManager.getSocksPassword(),
            limits.getOrNull(0) ?: 300u, limits.getOrNull(1) ?: 60u
        )
        TunnelControl().use { control ->
            check(activeTunnel.compareAndSet(null, control))
            try {
                runTunnel(fd, options, control)
            } finally {
                activeTunnel.compareAndSet(control, null)
            }
        }
    }

    private val geoFiles = listOf(AppConfig.GEOIP_DAT, AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT, AppConfig.GEOSITE_DAT)

    @Synchronized
    fun prepareGeo(context: Context, dir: File) {
        if (!available) return
        try {
            for (name in geoFiles) {
                val source = File(dir, name)
                val cache = File(context.noBackupFilesDir, "geo/$name.fst")
                if (source.isFile && !prepareGeoIndex(source.path, cache.path, name != AppConfig.GEOSITE_DAT)) {
                    LogUtil.w(AppConfig.TAG, "Could not prepare index for $name")
                }
            }
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Geo indexing unavailable", error)
        }
    }

    private fun checkGeoTags(context: Context, rules: List<V2rayConfig.RoutingBean.RulesBean>) {
        val dir = Utils.userAssetPath(context)
        for (name in geoFiles) {
            val ip = name != AppConfig.GEOSITE_DAT
            val prefix = when (name) {
                AppConfig.GEOIP_DAT -> "geoip:"
                AppConfig.GEOSITE_DAT -> "geosite:"
                else -> "ext:$name:"
            }
            val tags = rules.asSequence().flatMap { (if (ip) it.ip else it.domain).orEmpty() }
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).removePrefix("!").substringBefore('@') }
                .distinct().toList()
            if (tags.isEmpty()) continue
            val cache = File(context.noBackupFilesDir, "geo/$name.fst")
            val missing = missingGeoTags(File(dir, name).path, cache.path, ip, tags) ?: continue
            if (missing.isNotEmpty()) LogUtil.w(AppConfig.TAG, "${missing.size} unknown routing tags in $name")
        }
    }

    fun routingRules(context: Context, items: List<RulesetItem>): List<V2rayConfig.RoutingBean.RulesBean>? {
        if (!available) return null
        return try {
            val json = compileRoutingRules(JsonUtil.toJson(items), AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT)
            JsonUtil.fromJson(json, Array<V2rayConfig.RoutingBean.RulesBean>::class.java)?.toList()
                ?.also { checkGeoTags(context, it) }
        } catch (error: BridgeException) {
            LogUtil.e(AppConfig.TAG, "Rust route compilation failed", error)
            null
        } catch (error: LinkageError) {
            LogUtil.e(AppConfig.TAG, "Unable to load Rust route compiler", error)
            null
        }
    }

    fun subscriptionDocument(body: String): String? {
        if (!available) return null
        return try {
            decodeSubscription(body)
        } catch (error: LinkageError) {
            LogUtil.e(AppConfig.TAG, "Unable to load Rust subscription decoder", error)
            null
        }
    }

    private class DnsRoute(
        val ruleIndex: Int,
        val address: String,
        val tag: String?,
        val finalQuery: Boolean
    )

    fun dnsServers(
        rules: List<CoreConfigContext.RoutingDomainRule>,
        remote: List<String>,
        domestic: List<String>
    ): List<V2rayConfig.DnsBean.ServersBean>? {
        if (!available) return null
        return try {
            buildDnsServers(rules, remote, domestic)
        } catch (error: BridgeException) {
            LogUtil.e(AppConfig.TAG, "Rust DNS planning failed", error)
            null
        } catch (error: LinkageError) {
            LogUtil.e(AppConfig.TAG, "Unable to load Rust DNS planner", error)
            null
        }
    }

    internal fun buildDnsServers(
        rules: List<CoreConfigContext.RoutingDomainRule>,
        remote: List<String>,
        domestic: List<String>
    ): List<V2rayConfig.DnsBean.ServersBean>? {
        val json = planDns(JsonUtil.toJson(rules), remote, domestic)
        return JsonUtil.fromJson(json, Array<DnsRoute>::class.java)?.map { route ->
            V2rayConfig.DnsBean.ServersBean(
                address = route.address,
                domains = rules[route.ruleIndex].domain,
                skipFallback = if (route.tag != null) true else null,
                finalQuery = if (route.finalQuery) true else null,
                tag = route.tag
            )
        }
    }

    private class ParsedLink(
        val protocol: String,
        val host: String,
        val port: Int,
        val label: String,
        val credential: String,
        val method: String?,
        val options: List<List<String>>,
        val vmess: VmessQRCode?
    )

    fun parseLink(link: String): ProfileItem? {
        if (!available) return null
        when (link.substringBefore("://")) {
            "vless", "trojan", "ss", "vmess" -> Unit
            else -> return null
        }
        return try {
            fromParsedJson(parseProfile(link))
        } catch (_: BridgeException) {
            null
        } catch (error: LinkageError) {
            LogUtil.e(AppConfig.TAG, "Unable to load Rust profile parser", error)
            null
        }
    }

    internal fun fromParsedJson(json: String): ProfileItem? {
        val parsed = JsonUtil.fromJson(json, ParsedLink::class.java) ?: return null
        parsed.vmess?.let { return VmessFmt.fromQrCode(it) }
        val type = when (parsed.protocol) {
            "vless" -> EConfigType.VLESS
            "vmess" -> EConfigType.VMESS
            "trojan" -> EConfigType.TROJAN
            "shadowsocks" -> EConfigType.SHADOWSOCKS
            else -> return null
        }
        val query = parsed.options.associate { it[0] to it[1] }
        val profile = ProfileItem.create(type).apply {
            server = parsed.host
            serverPort = parsed.port.toString()
            remarks = parsed.label.ifEmpty { "none" }
            password = parsed.credential
        }
        if (type == EConfigType.SHADOWSOCKS) {
            // The existing SIP002 path maps plugin-specific options into transport settings.
            if ("plugin" in query) return null
            profile.method = parsed.method
            return profile
        }
        if (query.isEmpty()) {
            if (type != EConfigType.TROJAN) return null
            profile.network = NetworkType.TCP.type
            profile.insecure = false
        } else {
            getItemFormQuery(profile, query)
        }
        when (type) {
            EConfigType.VLESS -> profile.method = query["encryption"] ?: "none"
            EConfigType.VMESS -> profile.method = AppConfig.DEFAULT_SECURITY
            EConfigType.TROJAN -> profile.security = query["security"] ?: AppConfig.TLS
            else -> Unit
        }
        return profile
    }

    suspend fun outboundDelay(config: String, url: String): Long? {
        return try {
            probeOutbound(config, url)?.toLong()
        } catch (error: BridgeException) {
            LogUtil.w(AppConfig.TAG, "Rust outbound probe failed", error)
            null
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Rust outbound probe unavailable", error)
            null
        }
    }

    suspend fun exitInfo(
        url: String, port: Int, socks: Boolean, username: String?, password: String?
    ): SpeedtestManager.RemoteEndpointInfo? {
        if (port !in 1..65535) return null
        return try {
            fetchExitInfo(url, port.toUShort(), socks, username, password)?.let {
                SpeedtestManager.RemoteEndpointInfo(country = it.country, ipAddress = it.ipAddress)
            }
        } catch (error: BridgeException) {
            LogUtil.w(AppConfig.TAG, "Rust exit lookup failed", error)
            null
        } catch (error: LinkageError) {
            LogUtil.w(AppConfig.TAG, "Rust exit lookup unavailable", error)
            null
        }
    }

    suspend fun tcpBatch(endpoints: List<Pair<String, Int>>): List<Long>? {
        if (endpoints.isEmpty()) return emptyList()
        val targets = endpoints.map { (host, port) -> ProbeTarget.Tcp(host, port.toUShort()) }
        return try {
            pingProfiles(targets, targets.size.toUInt(), 1000u).map {
                (it as? ProbeResult.Success)?.millis?.toLong() ?: -1L
            }
        } catch (error: BridgeException) {
            LogUtil.e(AppConfig.TAG, "Rust TCP batch failed", error)
            null
        } catch (error: LinkageError) {
            LogUtil.e(AppConfig.TAG, "Unable to load Rust TCP probe", error)
            null
        }
    }
}
