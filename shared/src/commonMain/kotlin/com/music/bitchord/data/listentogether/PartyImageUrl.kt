package com.music.bitchord.data.listentogether

/**
 * Whether an untrusted party avatar/thumbnail may be handed to the platform
 * image loader. The server also enforces this policy, but clients must defend
 * themselves when joining older or self-hosted servers that have not updated.
 *
 * This is intentionally a syntactic check: image requests are still made
 * directly by the platform, never proxied through the party server.
 */
fun isSafePartyImageUrl(raw: String?): Boolean {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 4_096 } ?: return false
    if (value.any { it.isWhitespace() || it.code < 0x20 }) return false

    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return false
    val scheme = value.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return false

    val authority = value.substring(schemeEnd + 3).takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.isEmpty() || '@' in authority || '\\' in authority) return false

    val host: String
    val port: String?
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close <= 1) return false
        host = authority.substring(1, close).lowercase()
        val suffix = authority.substring(close + 1)
        if (suffix.isNotEmpty() && !suffix.startsWith(":")) return false
        port = suffix.removePrefix(":").takeIf { suffix.isNotEmpty() }
        if (':' !in host || !isSafePartyIpv6Host(host)) return false
    } else {
        if (authority.count { it == ':' } > 1) return false
        val colon = authority.lastIndexOf(':')
        host = (if (colon >= 0) authority.substring(0, colon) else authority)
            .lowercase()
            .removeSuffix(".")
        port = if (colon >= 0) authority.substring(colon + 1) else null
        if (host.isEmpty() || !isSafePartyDnsOrIpv4Host(host)) return false
    }

    if (port != null) {
        if (port.isEmpty() || port.any { it !in '0'..'9' }) return false
        val number = port.toIntOrNull() ?: return false
        if (number !in 1..65_535) return false
    }
    return true
}

private fun isSafePartyDnsOrIpv4Host(host: String): Boolean {
    if (
        host == "localhost" || host.endsWith(".localhost") ||
        host.endsWith(".local") || host.endsWith(".lan") ||
        host.endsWith(".internal") || host.endsWith(".home") ||
        host.endsWith(".home.arpa") || host.endsWith(".localdomain") ||
        host.endsWith(".test") || host.endsWith(".example") || host.endsWith(".invalid")
    ) return false

    val ipv4 = parseCanonicalIpv4(host)
    if (ipv4 != null) return isPublicPartyIpv4(ipv4)

    // Reject numeric/hex IPv4 spellings (127.1, 0x7f000001, 0177.0.0.1)
    // instead of relying on how different URL stacks canonicalise them.
    if (host.startsWith("0x") || host.all { it in '0'..'9' || it == '.' }) return false
    if (!host.contains('.')) return false
    val labels = host.split('.')
    if (labels.any { label ->
            label.isEmpty() || label.length > 63 ||
                label.first() == '-' || label.last() == '-' ||
                label.any { it !in 'a'..'z' && it !in '0'..'9' && it != '-' }
        }) return false
    return true
}

private fun parseCanonicalIpv4(host: String): List<Int>? {
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 }) return null
    val bytes = parts.map { part ->
        if (part.any { it !in '0'..'9' }) return null
        if (part.length > 1 && part.startsWith('0')) return null
        part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
    }
    return bytes
}

private fun isPublicPartyIpv4(bytes: List<Int>): Boolean {
    val a = bytes[0]
    val b = bytes[1]
    val c = bytes[2]
    return a != 0 && a != 10 && a != 127 && a < 224 &&
        !(a == 100 && b in 64..127) &&
        !(a == 169 && b == 254) &&
        !(a == 172 && b in 16..31) &&
        !(a == 192 && ((b == 0 && (c == 0 || c == 2)) || b == 168 || (b == 88 && c == 99))) &&
        !(a == 198 && (b in 18..19 || (b == 51 && c == 100))) &&
        !(a == 203 && b == 0 && c == 113)
}

private fun isSafePartyIpv6Host(host: String): Boolean {
    // Only global-unicast IPv6 (2000::/3) may be used as a remote image host.
    // This rejects loopback, unspecified, mapped IPv4, multicast, ULA, link-
    // local, site-local and other reserved ranges before looking at the URL.
    if (host.contains('.') || host.contains(":::")) return false
    val compression = host.indexOf("::")
    if (compression >= 0 && host.indexOf("::", compression + 2) >= 0) return false

    val groups = host.split(':')
    if (groups.any { group ->
            group.isNotEmpty() && (
                group.length > 4 ||
                    group.any { it !in '0'..'9' && it !in 'a'..'f' }
            )
        }
    ) return false

    val groupCount = groups.count { it.isNotEmpty() }
    if (compression >= 0) {
        // "::" must stand for at least one omitted 16-bit group.
        if (groupCount >= 8) return false
    } else if (groupCount != 8) {
        return false
    }

    // The prefix check applies to the actual first 16 bits, not the first
    // non-empty group. For example, ::2001:4860:... expands to 0000:0000:2001:...
    // and is outside 2000::/3 even though its first written group is 2001.
    val firstGroup = groups.firstOrNull()?.takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: 0
    val secondGroup = groups.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: 0
    val thirdGroup = groups.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: 0
    if (firstGroup !in 0x2000..0x3fff) return false

    // Documentation, transition, benchmarking, ORCHID and protocol-assignment ranges.
    if (
        firstGroup == 0x2002 || firstGroup == 0x3fff ||
        (firstGroup == 0x2001 && (
            secondGroup == 0x0000 ||
                secondGroup == 0x0002 && thirdGroup == 0x0000 ||
                secondGroup in 0x0010..0x001f ||
                secondGroup in 0x0020..0x002f ||
                secondGroup == 0x0db8
            ))
    ) return false
    return true
}
