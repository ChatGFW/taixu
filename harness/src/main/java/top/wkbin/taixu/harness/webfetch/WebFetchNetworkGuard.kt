package top.wkbin.taixu.harness.webfetch

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * `fetch_url` 网络层 SSRF 防护：
 * - 统一使用 OkHttp [HttpUrl] 解析与重定向展开，消除 URI/HttpUrl 解析差异；
 * - 拒绝非 http(s)、嵌入凭据、云元数据域名与私有/回环/链路本地/CGNAT/ULA 等非公网地址；
 * - 自定义 [SafePublicDns] 展开 IPv4-mapped IPv6（如 `::ffff:127.0.0.1`）及 NAT64 后逐一校验，
 *   将已验证的 [InetAddress] 原样交由 OkHttp 连接，防止 DNS Rebinding。
 */
internal object WebFetchNetworkGuard {

    private val BLOCKED_METADATA_ONLY_HOSTS = setOf(
        "metadata",
        "metadata.google.internal",
        "metadata.goog",
        "instance-data",
        "metadata.azure.com",
        "metadata.tencentyun.com",
        "metadata.aliyun.com",
        "169.254.169.254",
        "169.254.170.2",
        "100.100.100.200",
        "fd00:ec2::254",
    )

    private val BLOCKED_HOSTNAMES = BLOCKED_METADATA_ONLY_HOSTS + "localhost"

    private val IPV4_CANONICAL_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    fun parseAndValidateHttpUrl(rawUrl: String, allowPrivateForTest: Boolean = false): HttpUrl {
        val url = rawUrl.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("无法解析的 URL")
        require(url.scheme == "http" || url.scheme == "https") { "仅支持 http/https URL" }
        require(url.username.isEmpty() && url.password.isEmpty()) { "URL 不允许包含嵌入凭据" }
        val host = canonicalHost(url.host)
        require(host.isNotBlank()) { "URL 缺少主机名" }
        if (!allowPrivateForTest) {
            rejectBlockedHostname(host)
            // OkHttp 会将十进制/十六进制/八进制 IPv4 规范化为标准点分十进制，IPv6 会规范化为含冒号形式；
            // 仅对 IP 字面量调用 getByName（JVM 不触发网络 DNS 查询）即可在建连前直接拦截。
            if (isIpLiteral(host)) {
                val literal = runCatching { InetAddress.getByName(host) }.getOrNull()
                    ?: throw IllegalArgumentException("非法 IP 地址：$host")
                if (isBlockedAddress(literal)) {
                    throw IllegalArgumentException("禁止访问内网、回环或云元数据地址：$host")
                }
            }
        } else {
            require(host !in BLOCKED_METADATA_ONLY_HOSTS) { "禁止访问云元数据地址：$host" }
        }
        return url
    }

    fun resolveRedirect(current: HttpUrl, location: String, allowPrivateForTest: Boolean = false): HttpUrl {
        val next = current.resolve(location)
            ?: throw IllegalArgumentException("无法解析重定向地址：$location")
        return parseAndValidateHttpUrl(next.toString(), allowPrivateForTest)
    }

    internal class SafePublicDns(
        private val delegate: Dns = Dns.SYSTEM,
        private val allowPrivateForTest: Boolean = false,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val host = canonicalHost(hostname)
            if (!allowPrivateForTest) {
                rejectBlockedHostname(host)
            }
            val resolved = delegate.lookup(hostname)
            if (resolved.isEmpty()) {
                throw UnknownHostException("域名未返回任何 IP 地址：$hostname")
            }
            if (!allowPrivateForTest) {
                resolved.forEach { addr ->
                    if (isBlockedAddress(addr)) {
                        throw UnknownHostException("禁止访问内网、回环或云元数据地址：$hostname (${addr.hostAddress})")
                    }
                }
            }
            return resolved
        }
    }

    internal fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) {
            return isBlockedIpv4Bytes(bytes)
        }
        if (bytes.size == 16) {
            // IPv4-mapped IPv6 (::ffff:a.b.c.d) 与 IPv4-compatible IPv6 (::a.b.c.d)
            if (bytes.isIpv4MappedOrCompat()) {
                return isBlockedIpv4Bytes(bytes.copyOfRange(12, 16))
            }
            // NAT64 well-known prefix 64:ff9b::/96 或本地扩展 64:ff9b:1::/48
            if (bytes.isNat64WellKnownPrefix()) {
                return isBlockedIpv4Bytes(bytes.copyOfRange(12, 16))
            }
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            // Unique Local Address fc00::/7 (包含 AWS fd00:ec2::254)
            if ((b0 and 0xFE) == 0xFC) return true
            // Link-Local fe80::/10
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
            // Discard / Documentation 2001:db8::/32
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return true
        }
        return false
    }

    private fun rejectBlockedHostname(host: String) {
        if (host in BLOCKED_HOSTNAMES || host.endsWith(".localhost") || host.endsWith(".internal") || host.endsWith(".local")) {
            throw UnknownHostException("禁止访问本机或内网/元数据主机：$host")
        }
    }

    private fun canonicalHost(raw: String): String =
        raw.trim().lowercase().trimEnd('.').removeSurrounding("[", "]")

    private fun isIpLiteral(host: String): Boolean =
        IPV4_CANONICAL_REGEX.matches(host) || ':' in host

    private fun isBlockedIpv4Bytes(b: ByteArray): Boolean {
        val o0 = b[0].toInt() and 0xFF
        val o1 = b[1].toInt() and 0xFF
        val o2 = b[2].toInt() and 0xFF
        return when {
            o0 == 0 -> true // 0.0.0.0/8 ("This network")
            o0 == 10 -> true // 10.0.0.0/8 (RFC1918)
            o0 == 100 && (o1 and 0xC0) == 64 -> true // 100.64.0.0/10 (CGNAT + Alibaba 100.100.100.200)
            o0 == 127 -> true // 127.0.0.0/8 (Loopback)
            o0 == 169 && o1 == 254 -> true // 169.254.0.0/16 (Link-local + AWS/GCP/ECS metadata)
            o0 == 172 && o1 in 16..31 -> true // 172.16.0.0/12 (RFC1918)
            o0 == 192 && o1 == 0 && o2 == 0 -> true // 192.0.0.0/24 (IETF Protocol Assignments)
            o0 == 192 && o1 == 0 && o2 == 2 -> true // 192.0.2.0/24 (TEST-NET-1)
            o0 == 192 && o1 == 168 -> true // 192.168.0.0/16 (RFC1918)
            o0 == 198 && (o1 == 18 || o1 == 19) -> true // 198.18.0.0/15 (Benchmarking)
            o0 == 198 && o1 == 51 && o2 == 100 -> true // 198.51.100.0/24 (TEST-NET-2)
            o0 == 203 && o1 == 0 && o2 == 113 -> true // 203.0.113.0/24 (TEST-NET-3)
            o0 >= 224 -> true // 224.0.0.0/4 Multicast & 240.0.0.0/4 Reserved & 255.255.255.255
            else -> false
        }
    }

    private fun ByteArray.isIpv4MappedOrCompat(): Boolean {
        for (i in 0..9) if (this[i].toInt() != 0) return false
        val b10 = this[10].toInt() and 0xFF
        val b11 = this[11].toInt() and 0xFF
        val isMapped = b10 == 0xFF && b11 == 0xFF
        val isCompat = b10 == 0 && b11 == 0
        return isMapped || isCompat
    }

    private fun ByteArray.isNat64WellKnownPrefix(): Boolean =
        (this[0].toInt() and 0xFF) == 0x00 &&
            (this[1].toInt() and 0xFF) == 0x64 &&
            (this[2].toInt() and 0xFF) == 0xFF &&
            (this[3].toInt() and 0xFF) == 0x9B &&
            (4..11).all { this[it].toInt() == 0 }
}
