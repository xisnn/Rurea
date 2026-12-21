package com.dshpocket.agent.core

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

sealed interface MiniAppNetworkRequestCheck {
    data class Allow(val url: String, val host: String, val reason: String) : MiniAppNetworkRequestCheck
    data class Deny(
        val code: String,
        val message: String,
        val host: String? = null,
        val reason: String? = null,
    ) : MiniAppNetworkRequestCheck
}

/**
 * Pure-JVM network security guard for Mini App controlled public read-only HTTPS GET
 * (`fetchPublic` and `playAudio`). Enforces HTTPS-only, URL length cap, declared &
 * authorized domain whitelist, redirect hop limits with per-hop revalidation, and
 * strict SSRF IP filtering across IPv4 and IPv6 private/reserved spaces.
 */
object MiniAppNetworkPolicy {
    const val MAX_URL_LENGTH = 1024
    const val MAX_REDIRECTS = 3
    const val MIN_TIMEOUT_MS = 1_000
    const val DEFAULT_TIMEOUT_MS = 12_000
    const val MAX_TIMEOUT_MS = 20_000
    const val MAX_TEXT_BYTES = 2 * 1024 * 1024
    const val MAX_AUDIO_BYTES = 4 * 1024 * 1024

    fun clampTimeoutMs(requestedMs: Int?): Int {
        val value = requestedMs ?: DEFAULT_TIMEOUT_MS
        return value.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
    }

    fun validateRequestUrl(
        rawUrl: String,
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        allowOnceBypass: Boolean = false,
    ): MiniAppNetworkRequestCheck {
        if (rawUrl.isBlank()) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_URL", "请求地址不能为空")
        }
        if (rawUrl.length > MAX_URL_LENGTH) {
            return MiniAppNetworkRequestCheck.Deny("URL_TOO_LONG", "请求地址过长（上限 $MAX_URL_LENGTH 字符）")
        }
        if (rawUrl.any { it.isISOControl() || it.isWhitespace() }) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_URL", "请求地址包含非法空白或控制字符")
        }
        val uri = runCatching { URI(rawUrl) }.getOrElse {
            return MiniAppNetworkRequestCheck.Deny("INVALID_URL", "请求地址格式无效")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https") {
            return MiniAppNetworkRequestCheck.Deny("HTTPS_ONLY", "小工具仅允许发起 HTTPS 只读请求")
        }
        if (uri.rawUserInfo != null) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_URL", "请求地址不允许携带账号认证信息")
        }
        if (uri.port != -1 && uri.port != 443) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_PORT", "小工具仅允许访问标准 HTTPS 443 端口")
        }
        val rawHost = uri.host
        if (rawHost.isNullOrBlank()) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_URL", "请求地址缺少合法域名")
        }
        val normalizedHost = runCatching { MiniAppDeclaredPermissions.normalizePublicHost(rawHost) }.getOrElse {
            return MiniAppNetworkRequestCheck.Deny("INVALID_HOST", it.message ?: "不允许访问该主机地址")
        }

        return when (val decision = MiniAppPermissionPolicy.evaluateNetwork(declared, grant, normalizedHost, allowOnceBypass)) {
            is MiniAppNetworkPermissionDecision.Allow ->
                MiniAppNetworkRequestCheck.Allow(url = rawUrl, host = decision.host, reason = decision.reason)
            is MiniAppNetworkPermissionDecision.RequirePermission ->
                MiniAppNetworkRequestCheck.Deny(
                    code = "PERMISSION_REQUIRED",
                    message = "该小工具需要公开联网权限以访问 ${decision.host}",
                    host = decision.host,
                    reason = decision.reason,
                )
            is MiniAppNetworkPermissionDecision.Denied ->
                MiniAppNetworkRequestCheck.Deny(
                    code = decision.code,
                    message = decision.message,
                    host = decision.host,
                )
        }
    }

    fun validateRedirect(
        currentUrl: String,
        locationHeader: String?,
        redirectCount: Int,
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        allowOnceBypass: Boolean = false,
    ): MiniAppNetworkRequestCheck {
        if (redirectCount >= MAX_REDIRECTS) {
            return MiniAppNetworkRequestCheck.Deny("TOO_MANY_REDIRECTS", "重定向次数超过上限（最多 $MAX_REDIRECTS 次）")
        }
        val location = locationHeader?.trim().orEmpty()
        if (location.isEmpty()) {
            return MiniAppNetworkRequestCheck.Deny("INVALID_REDIRECT", "服务端返回了空的重定向目标")
        }
        val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrElse {
            return MiniAppNetworkRequestCheck.Deny("INVALID_REDIRECT", "重定向地址格式无效")
        }
        return validateRequestUrl(resolved, declared, grant, allowOnceBypass)
    }

    /** Returns null when all resolved IP addresses are public, or an error message if any address is blocked. */
    fun validateResolvedAddresses(addresses: List<InetAddress>): String? {
        if (addresses.isEmpty()) {
            return "域名解析结果为空，已拒绝请求"
        }
        for (addr in addresses) {
            if (!isPublicAddress(addr)) {
                return "目标地址解析到非公网 IP，已被 SSRF 安全策略拦截"
            }
        }
        return null
    }

    fun isPublicAddress(address: InetAddress): Boolean {
        if (
            address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isPublicIpv4(bytes)
            is Inet6Address -> isPublicIpv6(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        return when {
            b0 == 0 -> false                                    // 0.0.0.0/8 unspecified / this network
            b0 == 10 -> false                                   // 10.0.0.0/8 RFC 1918 private
            b0 == 100 && (b1 and 0xC0) == 64 -> false           // 100.64.0.0/10 CGNAT RFC 6598
            b0 == 127 -> false                                  // 127.0.0.0/8 loopback
            b0 == 169 && b1 == 254 -> false                     // 169.254.0.0/16 link-local / metadata
            b0 == 172 && b1 in 16..31 -> false                  // 172.16.0.0/12 RFC 1918 private
            b0 == 192 && b1 == 0 && b2 == 0 -> false            // 192.0.0.0/24 IETF protocol assignments
            b0 == 192 && b1 == 0 && b2 == 2 -> false            // 192.0.2.0/24 TEST-NET-1
            b0 == 192 && b1 == 168 -> false                     // 192.168.0.0/16 RFC 1918 private
            b0 == 198 && (b1 == 18 || b1 == 19) -> false        // 198.18.0.0/15 benchmark
            b0 == 198 && b1 == 51 && b2 == 100 -> false         // 198.51.100.0/24 TEST-NET-2
            b0 == 203 && b1 == 0 && b2 == 113 -> false          // 203.0.113.0/24 TEST-NET-3
            b0 >= 224 -> false                                  // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved/broadcast
            else -> true
        }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF

        // ::/128 (unspecified) and ::1/128 (loopback) and IPv4-compatible ::/96
        if ((0 until 12).all { bytes[it].toInt() == 0 }) {
            return false
        }
        // IPv4-mapped IPv6 ::ffff:0:0/96 -> enforce IPv4 public rules on last 4 bytes
        if ((0 until 10).all { bytes[it].toInt() == 0 } && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        // NAT64 64:ff9b::/96 and local-use 64:ff9b:1::/48
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            return false
        }
        // Discard-only 100::/64
        if (b0 == 0x01 && b1 == 0x00 && (2 until 8).all { bytes[it].toInt() == 0 }) {
            return false
        }
        // Unique Local Address (ULA) fc00::/7
        if ((b0 and 0xFE) == 0xFC) {
            return false
        }
        // Link-local fe80::/10 and deprecated site-local fec0::/10
        if (b0 == 0xFE && ((b1 and 0xC0) == 0x80 || (b1 and 0xC0) == 0xC0)) {
            return false
        }
        // Multicast ff00::/8
        if (b0 == 0xFF) {
            return false
        }
        // Documentation 2001:db8::/32
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) {
            return false
        }
        return true
    }

    fun isAllowedAudioContentType(contentType: String?, bytes: ByteArray? = null): Boolean {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.startsWith("audio/") || mime == "application/ogg") {
            return true
        }
        if ((mime.isEmpty() || mime == "application/octet-stream") && bytes != null) {
            return looksLikeAudioBytes(bytes)
        }
        return false
    }

    fun looksLikeAudioBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // ID3 (MP3), MPEG sync frame, OggS, RIFF (WAV), fLaC, MP4/M4A ftyp
        if (b0 == 0x49 && b1 == 0x44 && b2 == 0x33) return true // ID3
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return true    // MP3/AAC ADTS frame sync
        if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return true // OggS
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return true // RIFF
        if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return true // fLaC
        if (bytes.size >= 8 && bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() &&
            bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte()
        ) {
            return true // ftyp (m4a / mp4 audio)
        }
        return false
    }
}
