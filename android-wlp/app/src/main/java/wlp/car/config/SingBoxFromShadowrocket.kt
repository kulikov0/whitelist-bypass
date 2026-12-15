package wlp.car.config

object SingBoxFromShadowrocket {
    fun toSingBoxJson(confText: String): String {
        val sections = parseSections(confText)
        val proxyLines = sections["proxy"].orEmpty()
        val ruleLines = sections["rule"].orEmpty()

        val outbounds = mutableListOf<String>()
        val proxyTags = mutableListOf<String>()
        for (line in proxyLines) {
            val outbound = proxyLineToOutbound(line) ?: continue
            outbounds += outbound.json
            proxyTags += outbound.tag
        }
        if (proxyTags.isEmpty()) throw IllegalArgumentException("no proxies in conf")

        outbounds += obj(
            "type" to str("selector"),
            "tag" to str("proxy"),
            "outbounds" to arr(proxyTags.map { str(it) }),
            "interrupt_exist_connections" to "true",
        )
        outbounds += obj("type" to str("direct"), "tag" to str("direct"))
        outbounds += obj("type" to str("block"), "tag" to str("block"))

        val routeRules = mutableListOf<String>()
        // Hub is blocked on RU carrier DIRECT; always fetch config via PROXY.
        routeRules +=
            obj(
                "domain_suffix" to arr(listOf(str("ruserverhub.ru"))),
                "outbound" to str("proxy"),
            )
        var finalOutbound = "direct"
        for (line in ruleLines) {
            val parts = line.split(',').map { it.trim() }
            if (parts.firstOrNull()?.uppercase() == "FINAL" && parts.size >= 2) {
                finalOutbound = outboundTagFor(parts[1])
                continue
            }
            ruleToSingBox(line)?.let { routeRules += it }
        }
        routeRules += obj("protocol" to str("dns"), "action" to str("hijack-dns"))

        val dnsServers = mutableListOf(
            obj("type" to str("udp"), "tag" to str("dns-remote"), "server" to str("1.1.1.1")),
            obj("type" to str("local"), "tag" to str("dns-local")),
        )

        val root = obj(
            "log" to obj("level" to str("info")),
            "dns" to obj(
                "servers" to arr(dnsServers),
                "final" to str("dns-remote"),
                "strategy" to str("ipv4_only"),
            ),
            "inbounds" to arr(
                listOf(
                    obj(
                        "type" to str("tun"),
                        "tag" to str("tun-in"),
                        "interface_name" to str("wlp-tun"),
                        "address" to arr(listOf(str("172.19.0.1/30"))),
                        "mtu" to "9000",
                        "auto_route" to "true",
                        "strict_route" to "true",
                        "stack" to str("system"),
                    )
                )
            ),
            "outbounds" to arr(outbounds),
            "route" to obj(
                "rules" to arr(routeRules),
                "final" to str(finalOutbound),
                "auto_detect_interface" to "true",
            ),
        )
        return root
    }

    private data class Outbound(val tag: String, val json: String)

    private fun parseSections(text: String): Map<String, List<String>> {
        val map = mutableMapOf<String, MutableList<String>>()
        var section = ""
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("#!")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).lowercase()
                map.putIfAbsent(section, mutableListOf())
                continue
            }
            map.getOrPut(section) { mutableListOf() }.add(line)
        }
        return map
    }

    private fun proxyLineToOutbound(line: String): Outbound? {
        val name = line.substringBefore("=").trim()
        val rhs = line.substringAfter("=").trim()
        val parts = rhs.split(',').map { it.trim() }
        if (name.isEmpty() || parts.size < 3) return null
        val type = parts[0].lowercase()
        val host = parts[1]
        val port = parts[2].toIntOrNull() ?: return null
        val kv = parts.drop(3).mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
        }.toMap()

        return when (type) {
            "vless" -> {
                val uuid = kv["password"] ?: return null
                val tlsEnabled = kv["tls"].equals("true", ignoreCase = true)
                val fields = mutableListOf(
                    "type" to str("vless"),
                    "tag" to str(name),
                    "server" to str(host),
                    "server_port" to port.toString(),
                    "uuid" to str(uuid),
                )
                val flow = kv["flow"].orEmpty()
                if (flow.isNotBlank()) fields += "flow" to str(flow)
                if (tlsEnabled) {
                    val tlsFields = mutableListOf(
                        "enabled" to "true",
                        "server_name" to str(kv["sni"] ?: host),
                        "utls" to obj(
                            "enabled" to "true",
                            "fingerprint" to str(kv["fp"] ?: "chrome"),
                        ),
                    )
                    val pbk = kv["pbk"]
                    if (!pbk.isNullOrBlank()) {
                        tlsFields += "reality" to obj(
                            "enabled" to "true",
                            "public_key" to str(pbk),
                            "short_id" to str(kv["sid"] ?: ""),
                        )
                    }
                    fields += "tls" to obj(*tlsFields.toTypedArray())
                }
                Outbound(name, obj(*fields.toTypedArray()))
            }
            "hysteria2" -> {
                val password = kv["password"] ?: return null
                Outbound(
                    name,
                    obj(
                        "type" to str("hysteria2"),
                        "tag" to str(name),
                        "server" to str(host),
                        "server_port" to port.toString(),
                        "password" to str(password),
                        "tls" to obj(
                            "enabled" to "true",
                            "server_name" to str(kv["sni"] ?: host),
                            "insecure" to kv["skip-cert-verify"].equals("true", ignoreCase = true).toString(),
                        ),
                    )
                )
            }
            else -> null
        }
    }

    private fun outboundTagFor(policy: String): String =
        when (policy.uppercase()) {
            "DIRECT" -> "direct"
            "REJECT", "BLOCK" -> "block"
            else -> "proxy"
        }

    private fun ruleToSingBox(line: String): String? {
        val parts = line.split(',').map { it.trim() }
        if (parts.isEmpty()) return null
        val kind = parts[0].uppercase()
        return when {
            // FINAL is handled as route.final — an empty matcher rule would steal all traffic.
            kind == "FINAL" -> null
            kind == "DOMAIN-SUFFIX" && parts.size >= 3 ->
                obj(
                    "domain_suffix" to arr(listOf(str(parts[1]))),
                    "outbound" to str(outboundTagFor(parts[2])),
                )
            kind == "DOMAIN" && parts.size >= 3 ->
                obj(
                    "domain" to arr(listOf(str(parts[1]))),
                    "outbound" to str(outboundTagFor(parts[2])),
                )
            kind == "DOMAIN-KEYWORD" && parts.size >= 3 ->
                obj(
                    "domain_keyword" to arr(listOf(str(parts[1]))),
                    "outbound" to str(outboundTagFor(parts[2])),
                )
            kind == "IP-CIDR" && parts.size >= 3 ->
                obj(
                    "ip_cidr" to arr(listOf(str(parts[1]))),
                    "outbound" to str(outboundTagFor(parts[2])),
                )
            else -> null
        }
    }

    private fun str(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun arr(values: List<String>): String = values.joinToString(prefix = "[", postfix = "]")

    private fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(prefix = "{", postfix = "}") { (k, v) -> "\"$k\": $v" }
}
