package wlp.car.wlp

import java.net.InetAddress
import java.util.Locale

data class ParsedProxyRoutes(
    val suffixes: List<String>,
    val exact: Set<String>,
    val keywords: List<String>,
    val cidrs: List<String>,
) {
    fun matchDomains(): List<String> {
        val domains = mutableListOf<String>()
        domains += suffixes
        domains += exact
        for (keyword in keywords) {
            if (keyword.contains('.')) domains += keyword
        }
        return domains.distinct().sorted()
    }

    /** Fake-IP pool + rule CIDRs for VpnService include routes. */
    fun ipv4Cidrs(): List<String> = listOf(FAKE_NET) + cidrs.sorted()

    fun matches(host: String): Boolean {
        val name = normalizeHost(host)
        if (name.isEmpty() || callDirect(name)) return false
        if (name in exact) return true
        for (suffix in suffixes) {
            if (name == suffix || name.endsWith(".$suffix")) return true
        }
        for (keyword in keywords) {
            if (keyword.length >= 4 && name.contains(keyword)) return true
        }
        return false
    }

    companion object {
        const val FAKE_NET = "198.18.0.0/15"
        const val FAKE_DNS = "198.18.0.2"

        private val callDirectSuffixes =
            listOf(
                "vk.ru",
                "vk.com",
                "vk.me",
                "userapi.com",
                "okcdn.ru",
                "vkuser.net",
                "vkuservideo.net",
                "vkuseraudio.net",
                "vk-cdn.net",
                "mycdn.me",
            )

        fun normalizeHost(host: String): String =
            host.trim().lowercase(Locale.US).trim('.')

        fun callDirect(host: String): Boolean {
            val name = normalizeHost(host)
            if (name.isEmpty()) return false
            return callDirectSuffixes.any { name == it || name.endsWith(".$it") }
        }

        fun parse(text: String): ParsedProxyRoutes {
            val suffixes = mutableListOf<String>()
            val exact = mutableSetOf<String>()
            val keywords = mutableListOf<String>()
            val cidrs = mutableListOf<String>()
            val seenDomain = mutableSetOf<String>()
            val seenCidr = mutableSetOf<String>()

            for (rawLine in text.lineSequence()) {
                val raw = rawLine.trim()
                if (raw.isEmpty() || raw.startsWith("#")) continue
                val parts = raw.split(',')
                if (parts.size < 2) continue
                val kind = parts[0].trim()
                val value = parts[1].trim()
                if (parts.size >= 3 && parts[2].trim() != "PROXY") continue
                when (kind) {
                    "DOMAIN-SUFFIX", "DOMAIN", "DOMAIN-KEYWORD" -> {
                        val host = normalizeHost(value)
                        if (host.isEmpty() || callDirect(host) || host.any { it in " /:@" }) continue
                        val key = "$kind $host"
                        if (!seenDomain.add(key)) continue
                        when (kind) {
                            "DOMAIN-SUFFIX" -> suffixes += host
                            "DOMAIN" -> exact += host
                            else -> keywords += host
                        }
                    }
                    "IP-CIDR" -> {
                        val prefix = parseV4Prefix(value) ?: continue
                        if (prefix.bits < 8) continue
                        if (!seenCidr.add(prefix.masked)) continue
                        cidrs += prefix.masked
                    }
                }
            }
            if (suffixes.isEmpty() && exact.isEmpty() && keywords.isEmpty() && cidrs.isEmpty()) {
                throw IllegalArgumentException("proxy routes: no rules")
            }
            return ParsedProxyRoutes(suffixes, exact, keywords, cidrs)
        }

        private data class V4Prefix(val masked: String, val bits: Int)

        private fun parseV4Prefix(value: String): V4Prefix? {
            val slash = value.indexOf('/')
            if (slash <= 0) return null
            val addr = value.substring(0, slash)
            val bits = value.substring(slash + 1).toIntOrNull() ?: return null
            if (bits !in 0..32) return null
            val bytes =
                try {
                    InetAddress.getByName(addr).address
                } catch (_: Exception) {
                    return null
                }
            if (bytes.size != 4) return null
            val mask = if (bits == 0) 0 else (-1 shl (32 - bits))
            var ip = 0
            for (b in bytes) {
                ip = (ip shl 8) or (b.toInt() and 0xff)
            }
            ip = ip and mask
            val maskedBytes =
                byteArrayOf(
                    ((ip ushr 24) and 0xff).toByte(),
                    ((ip ushr 16) and 0xff).toByte(),
                    ((ip ushr 8) and 0xff).toByte(),
                    (ip and 0xff).toByte(),
                )
            val host = InetAddress.getByAddress(maskedBytes).hostAddress ?: return null
            return V4Prefix("$host/$bits", bits)
        }
    }
}
