package com.v2ray.ang.handler

import android.os.Process
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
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
import com.v2ray.ang.rustcore.compileRoutingRules
import com.v2ray.ang.rustcore.decodeSubscription
import com.v2ray.ang.rustcore.parseProfile
import com.v2ray.ang.rustcore.pingProfiles
import com.v2ray.ang.rustcore.planDns
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil

internal object RustBackend : FmtBase() {
    val available by lazy { Process.is64Bit() }

    fun routingRules(items: List<RulesetItem>): List<V2rayConfig.RoutingBean.RulesBean>? {
        if (!available) return null
        return try {
            val json = compileRoutingRules(JsonUtil.toJson(items), AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT)
            JsonUtil.fromJson(json, Array<V2rayConfig.RoutingBean.RulesBean>::class.java)?.toList()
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
