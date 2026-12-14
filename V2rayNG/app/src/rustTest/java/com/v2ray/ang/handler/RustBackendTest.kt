package com.v2ray.ang.handler

import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.rustcore.parseProfile
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64

class RustBackendTest {
    private fun parse(link: String) = RustBackend.fromParsedJson(parseProfile(link))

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
