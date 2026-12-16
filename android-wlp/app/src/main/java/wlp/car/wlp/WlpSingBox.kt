package wlp.car.wlp

object WlpSingBox {
    fun toSingBoxJson(
        routes: ParsedProxyRoutes,
        socksHost: String = "127.0.0.1",
        socksPort: Int = 1081,
        socksUser: String = "wlp",
        socksPass: String = "wlp",
    ): String {
        val domains = routes.matchDomains()
        val cidrs = routes.ipv4Cidrs()
        val domainRules =
            if (domains.isEmpty()) {
                ""
            } else {
                obj(
                    "domain_suffix" to arr(domains.map { str(it) }),
                    "server" to str("dns-fakeip"),
                )
            }
        val dnsRules = if (domainRules.isEmpty()) "[]" else arr(listOf(domainRules))
        val routeAddress = arr(cidrs.map { str(it) })

        return obj(
            "log" to obj("level" to str("info")),
            "dns" to
                obj(
                    "servers" to
                        arr(
                            listOf(
                                obj(
                                    "type" to str("udp"),
                                    "tag" to str("dns-remote"),
                                    "server" to str("1.1.1.1"),
                                ),
                                obj(
                                    "type" to str("fakeip"),
                                    "tag" to str("dns-fakeip"),
                                    "inet4_range" to str(ParsedProxyRoutes.FAKE_NET),
                                ),
                                obj("type" to str("local"), "tag" to str("dns-local")),
                            ),
                        ),
                    "rules" to dnsRules,
                    "final" to str("dns-remote"),
                    "strategy" to str("ipv4_only"),
                    "independent_cache" to "true",
                ),
            "inbounds" to
                arr(
                    listOf(
                        obj(
                            "type" to str("tun"),
                            "tag" to str("tun-wlp"),
                            "interface_name" to str("wlp-split"),
                            "address" to arr(listOf(str("172.19.0.1/30"))),
                            "mtu" to "1500",
                            "auto_route" to "true",
                            "strict_route" to "false",
                            "stack" to str("system"),
                            "inet4_route_address" to routeAddress,
                        ),
                    ),
                ),
            "outbounds" to
                arr(
                    listOf(
                        obj(
                            "type" to str("socks"),
                            "tag" to str("proxy"),
                            "server" to str(socksHost),
                            "server_port" to socksPort.toString(),
                            "username" to str(socksUser),
                            "password" to str(socksPass),
                        ),
                        obj("type" to str("direct"), "tag" to str("direct")),
                        obj("type" to str("block"), "tag" to str("block")),
                    ),
                ),
            "route" to
                obj(
                    "rules" to
                        arr(
                            listOf(
                                obj("protocol" to str("dns"), "action" to str("hijack-dns")),
                            ),
                        ),
                    "final" to str("proxy"),
                    "auto_detect_interface" to "true",
                ),
        )
    }

    private fun str(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun arr(items: List<String>) = items.joinToString(prefix = "[", postfix = "]")

    private fun obj(vararg pairs: Pair<String, String>): String =
        pairs.joinToString(prefix = "{", postfix = "}") { (k, v) -> "\"$k\": $v" }
}
