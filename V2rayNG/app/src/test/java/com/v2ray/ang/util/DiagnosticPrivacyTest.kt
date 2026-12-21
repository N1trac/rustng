package com.v2ray.ang.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class DiagnosticPrivacyTest {
    @Test
    fun masksEndpointsLinksAndCredentials() {
        listOf(
            "https://example.org/a?token=abc", "vless://uuid@host:443#Name",
            "10.8.0.4:443", "2001:db8::8", "fe80::", "::1", "2001:db8:0:1:0:2:0:3",
            "example.org:443", "сервер.рф", "12345678-0000-0000-0000-123456789abc",
            "Authorization: Bearer abc", "token=abc", "private_key=abc", """"password":"my secret"""",
            "a".repeat(48)
        ).forEach { value -> assertEquals("failed […]", DiagnosticPrivacy.mask("failed $value"), value) }
    }

    @Test
    fun preservesTimingAndHelpfulErrorCodes() {
        assertEquals("12-14 08:42:13.177 E HTTP 403 timeout", DiagnosticPrivacy.mask("12-14 08:42:13.177 E HTTP 403 timeout"))
        val log = DiagnosticPrivacy.mask("dial tcp [2001:db8::1]:443 failed for user.example.org and 10.1.1.1")
        for (secret in listOf("db8", "example", "10.1.1")) assertFalse(log.contains(secret))
    }
}
