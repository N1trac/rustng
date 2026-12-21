package com.v2ray.ang.util

/** Best-effort masking before diagnostics reach the screen, clipboard or share sheet. */
internal object DiagnosticPrivacy {
    private const val MASK = "[…]"
    private val uri = Regex("""(?i)\b[a-z][a-z0-9+.-]{0,30}://\S+""")
    private val authorization = Regex("""(?i)\b(?:authorization|proxy-authorization|cookie|set-cookie)\s*[:=].*""")
    private val secret = Regex(
        """(?i)["']?\b(?:password|passwd|pass|token|access[_-]?token|api[_-]?key|private[_-]?key|secret|uuid|psk|sid|id|sni|address|host|serverName)["']?\s*[:=]\s*(?:"[^"]*"|'[^']*'|[^\s,;}]+)"""
    )
    private val identifier = Regex("""(?i)\b[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\b|[a-z0-9_+/=-]{32,}""")
    private val ipv4 = Regex("""(?<!\d)(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?""")
    private val ipv6 = Regex(
        """(?i)(?<![\da-f:])(?:[\da-f]{1,4}:){7}[\da-f]{1,4}\b|(?<![\da-f:])(?:[\da-f]{1,4}:){0,6}[\da-f]{0,4}::(?:[\da-f]{1,4}:){0,6}[\da-f]{0,4}"""
    )
    private val hostname = Regex(
        """(?i)(?<![\w.-])(?:[\p{L}\d_-]{1,63}\.){1,127}[\p{L}]{2,63}(?![\p{L}\d_-])(?::\d{1,5})?"""
    )

    fun mask(line: String): String {
        var result = authorization.replace(line, MASK)
        result = uri.replace(result, MASK)
        result = secret.replace(result, MASK)
        result = identifier.replace(result, MASK)
        result = ipv6.replace(result, MASK)
        result = ipv4.replace(result, MASK)
        return hostname.replace(result, MASK)
    }
}
