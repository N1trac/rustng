package com.v2ray.ang.handler

import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.rustcore.compileRoutingRules
import com.v2ray.ang.rustcore.TrafficMeter
import com.v2ray.ang.rustcore.TunnelControl
import com.v2ray.ang.rustcore.decodeSubscription
import com.v2ray.ang.rustcore.fetchSubscription
import com.v2ray.ang.rustcore.startProxyCore
import java.net.Socket
import org.junit.jupiter.api.Assertions.assertNotNull
import com.v2ray.ang.rustcore.evaluateRoute
import com.v2ray.ang.rustcore.missingGeoTags
import com.v2ray.ang.rustcore.prepareGeoIndex
import com.v2ray.ang.rustcore.parseProfile
import com.v2ray.ang.util.JsonUtil
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64

class RustBackendTest {
    @Test
    fun nativeCoreOwnsListenerAndReleasesItOnShutdown() {
        val local = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, local).use { it.localPort }
        val config = """
            {"inbounds":[{"listen":"127.0.0.1","protocol":"socks","port":$port,"settings":{"udp":true}}],
             "outbounds":[{"tag":"proxy","protocol":"trojan","settings":{"address":"proxy.invalid","port":443,"password":"test"},
              "streamSettings":{"network":"tcp","security":"tls","tlsSettings":{}}}]}
        """.trimIndent()
        assertNull(startProxyCore(config.replace("127.0.0.1", "0.0.0.0")))
        repeat(2) {
            val core = startProxyCore(config)
            assertNotNull(core)
            requireNotNull(core).use {
                Socket(local, port).use { socket ->
                    socket.soTimeout = 2000
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    assertEquals(5, socket.getInputStream().read())
                    assertEquals(0, socket.getInputStream().read())
                    assertEquals(0L, core.sample().proxyTx.toLong())
                    assertTrue(core.shutdown())
                }
            }
        }
    }

    @Test
    fun subscriptionTokenStaysOutOfProxyHandshake() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 5000
            val job = async(Dispatchers.IO) {
                fetchSubscription("https://feed.invalid/list", "android-test", mapOf("X-Token" to "test-only"),
                    listener.localPort.toUShort(), "", "", 3000u)
            }
            listener.accept().use { socket ->
                socket.soTimeout = 3000
                val reader = socket.getInputStream().bufferedReader()
                assertTrue(reader.readLine().startsWith("CONNECT feed.invalid:443 "))
                val lines = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                assertTrue(lines.none { it.contains("test-only") })
                assertTrue(lines.none { it.startsWith("Proxy-Authorization:", true) })
                socket.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray())
            }
            assertNull(job.await())
        }
    }

    private fun parse(link: String) = RustBackend.fromParsedJson(parseProfile(link))

    @Test
    fun importsWrappedYamlThroughBridge() {
        val yaml = "links:\n  - 'trojan://p%40ss@example.org:443#A'"
        val document = decodeSubscription(Base64.getEncoder().encodeToString(yaml.toByteArray()))
        assertEquals("p@ss", parse(requireNotNull(document))?.password)
    }

    @Test
    fun preservesFirstMatchAcrossAndroidCompilation() {
        val items = listOf(
            RulesetItem(id = "a", domain = listOf("domain:example.org"), outboundTag = "direct"),
            RulesetItem(id = "b", domain = listOf("full:mail.example.org"), outboundTag = "block"),
            RulesetItem(id = "c", domain = listOf("full:other.net"), outboundTag = "proxy")
        )
        val original = JsonUtil.toJson(items)
        val compiled = compileRoutingRules(original, "regions.dat")
        val rules = requireNotNull(JsonUtil.fromJson(compiled, Array<V2rayConfig.RoutingBean.RulesBean>::class.java))
        assertEquals(listOf("direct", "proxy"), rules.map { it.outboundTag })
        val target = """{"domain":"mail.example.org","port":443}"""
        val decision = evaluateRoute(original, target, "", "")
        assertTrue(decision.contains("direct"))
        assertEquals(decision, evaluateRoute(compiled, target, "", ""))
        assertTrue(evaluateRoute(original, """{"domain":"unknown.net"}""", "", "").contains("no_match"))
    }

    @Test
    fun opensOnlyCurrentGeoSnapshots(@TempDir dir: File) {
        val source = File(dir, "geoip.dat")
        val cache = File(dir, "geo/${source.name}.fst").path
        val tags = listOf("ru", "absent")
        // GeoIPList with a single RU group and 10.0.0.0/8.
        source.writeBytes(byteArrayOf(10, 14, 10, 2, 82, 85, 18, 8, 10, 4, 10, 0, 0, 0, 16, 8))
        assertNull(missingGeoTags(source.path, cache, true, tags))
        assertTrue(prepareGeoIndex(source.path, cache, true))
        assertEquals(listOf("absent"), missingGeoTags(source.path, cache, true, tags))
        val rules = JsonUtil.toJson(listOf(
            RulesetItem(ip = listOf("geoip:ru"), outboundTag = "direct"),
            RulesetItem(network = "tcp", outboundTag = "proxy")
        ))
        fun decision() = evaluateRoute(rules, """{"ip":"10.1.1.1","network":"tcp"}""", dir.path, File(dir, "geo").path)
        assertTrue(decision().contains("direct"))
        source.writeBytes(byteArrayOf(10, 14))
        assertTrue(decision().contains("defer"))
        assertNull(missingGeoTags(source.path, cache, true, tags))
        assertTrue(!prepareGeoIndex(source.path, cache, true))
    }

    @Test
    fun compilesEnabledAndroidRules() {
        val items = listOf(
            RulesetItem(enabled = false, outboundTag = "block"),
            RulesetItem(ip = listOf("geoip:private", "geoip:ru"), domain = listOf("domain:example.org"),
                process = listOf("org.example"), outboundTag = "direct")
        )
        val json = compileRoutingRules(JsonUtil.toJson(items), "regions.dat")
        val rule = requireNotNull(JsonUtil.fromJson(json, Array<V2rayConfig.RoutingBean.RulesBean>::class.java)).single()
        assertEquals("field", rule.type)
        assertEquals("direct", rule.outboundTag)
        assertEquals(listOf("ext:regions.dat:private", "geoip:ru"), rule.ip)
        assertEquals(items.last().domain, rule.domain)
        assertEquals(items.last().process, rule.process)
    }

    @Test
    fun plansDnsInRuleOrder() {
        val rules = listOf(
            CoreConfigContext.RoutingDomainRule(listOf("domain:blocked.example"), "block"),
            CoreConfigContext.RoutingDomainRule(listOf("geosite:category-ru", "geosite:spotify"), "direct"),
            CoreConfigContext.RoutingDomainRule(listOf("domain:example.org"), "proxy")
        )
        val servers = requireNotNull(RustBackend.buildDnsServers(rules, listOf("https://dns.example/query"), listOf("1.1.1.1", "tls://dns.example")))
        assertEquals(3, servers.size)
        assertEquals("domestic-dns_1_0", servers[0].tag)
        assertEquals(rules[1].domain, servers[0].domains)
        assertNull(servers[0].finalQuery)
        assertEquals(true, servers[1].finalQuery)
        assertEquals(true, servers[1].skipFallback)
        assertNull(servers[2].skipFallback)
        assertEquals(rules[2].domain, servers[2].domains)
    }

    @Test
    fun preservesRealityAndEncodedOptions() {
        val profile = requireNotNull(parse("vless://id@[::1]:443?security=reality&flow=xtls-rprx-vision&pbk=a+b==#Test%20A"))
        assertEquals(EConfigType.VLESS, profile.configType)
        assertEquals("::1", profile.server)
        assertEquals("443", profile.serverPort)
        assertEquals("Test A", profile.remarks)
        assertEquals("reality", profile.security)
        assertEquals("xtls-rprx-vision", profile.flow)
        assertEquals("a+b==", profile.publicKey)
    }

    @Test
    fun mapsVmessAndPasswordProfiles() {
        val payload = """{"add":"example.org","port":443,"id":"key","net":"ws","path":"/ws"}"""
        val vmess = requireNotNull(parse("vmess://" + Base64.getEncoder().encodeToString(payload.toByteArray())))
        assertEquals("ws", vmess.network)
        assertEquals("/ws", vmess.path)
        assertEquals("443", vmess.serverPort)
        val trojan = requireNotNull(parse("trojan://p%40ss@example.org:443"))
        assertEquals("tls", trojan.security)
        assertEquals("p@ss", trojan.password)
        val ss = requireNotNull(parse("ss://aes-256-gcm:x@example.org:8388"))
        assertEquals("aes-256-gcm", ss.method)
        assertEquals("x", ss.password)
        assertNull(parse("ss://aes-256-gcm:x@example.org:8388/?plugin=obfs-local"))
    }

    @Test
    fun stoppedTunnelCannotAcknowledgeAProfileChange() {
        TunnelControl().use { control ->
            assertEquals(false, control.changePort(10808u))
        }
        assertEquals(false, RustBackend.changeTunnelPort(0))
    }

    @Test
    fun notificationCountersSeparateDirectAndProxyTraffic() {
        TrafficMeter().use { meter ->
            meter.ingest("direct,uplink,50;proxy,downlink,100;group,downlink,20;block,downlink,80;")
            val sample = meter.drain()
            assertEquals(50L, sample.directTx.toLong())
            assertEquals(120L, sample.proxyRx.toLong())
            assertEquals(0L, sample.proxyTx.toLong())
            assertEquals(0L, meter.drain().proxyRx.toLong())
        }
    }

    @Test
    fun unsupportedOutboundStaysOnXrayWithoutConnecting() = runBlocking {
        val url = "https://www.gstatic.com/generate_204"
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            val base = """{"outbounds":[{"tag":"proxy","protocol":"trojan","settings":{"address":"127.0.0.1","port":${listener.localPort},"password":"test"},"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{}}}]}"""
            assertNull(RustBackend.outboundDelay(base, "https://custom.invalid/"))
            assertNull(RustBackend.outboundDelay(base.replace("\"tls\"", "\"reality\""), url))
            assertNull(RustBackend.outboundDelay(base.replace("{}", """{"fingerprint":"chrome"}"""), url))
            listener.soTimeout = 150
            org.junit.jupiter.api.Assertions.assertThrows(java.net.SocketTimeoutException::class.java) {
                listener.accept().close()
            }
            Unit
        }
    }

    @Test
    fun exitLookupRejectsInvalidInputAndProxyDenial() = runBlocking {
        val url = "https://exit.invalid/geoip"
        assertNull(RustBackend.exitInfo(url, 65536, false, null, null))
        assertNull(RustBackend.exitInfo(url, 1, true, "user", null))
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 4000
            val request = async(Dispatchers.IO) {
                RustBackend.exitInfo(url, listener.localPort, false, null, null)
            }
            listener.accept().use { socket ->
                socket.soTimeout = 3000
                val input = socket.getInputStream().bufferedReader()
                assertEquals("CONNECT exit.invalid:443 HTTP/1.1", input.readLine())
                while (!input.readLine().isNullOrEmpty()) Unit
                socket.getOutputStream().write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray())
            }
            assertNull(request.await())
        }
    }

    @Test
    fun cancellingLookupClosesPendingSocksHandshake() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 4000
            val request = async(Dispatchers.IO) {
                RustBackend.exitInfo("https://exit.invalid", listener.localPort, true, null, null)
            }
            listener.accept().use { socket ->
                socket.soTimeout = 3000
                val input = socket.getInputStream()
                assertEquals(5, input.read())
                val methods = input.read()
                assertTrue(methods > 0)
                repeat(methods) { assertTrue(input.read() >= 0) }
                request.cancelAndJoin()
                assertEquals(-1, input.read())
            }
        }
    }

    @Test
    fun tcpBridgeReturnsResultsInOrder() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
            val delays = runBlocking {
                RustBackend.tcpBatch(listOf("127.0.0.1" to listener.localPort, "" to 80))
            }
            assertTrue(requireNotNull(delays).first() >= 0)
            assertEquals(-1L, delays.last())
        }
    }
}
