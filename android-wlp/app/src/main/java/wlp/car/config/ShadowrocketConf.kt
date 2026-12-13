package wlp.car.config

data class ProxyEndpoint(
    val name: String,
    val type: String,
    val host: String,
    val port: Int,
)

data class ParsedConf(
    val updateUrl: String?,
    val proxies: List<ProxyEndpoint>,
    val proxyGroupNames: List<String>,
) {
    fun primaryEndpoints(): List<ProxyEndpoint> {
        if (proxyGroupNames.isEmpty()) return proxies
        val byName = proxies.associateBy { it.name }
        return proxyGroupNames.mapNotNull { byName[it] }
    }
}

object ShadowrocketConf {
    fun parse(text: String): ParsedConf {
        var section = ""
        var updateUrl: String? = null
        val proxies = mutableListOf<ProxyEndpoint>()
        var groupNames = emptyList<String>()

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("#!")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).lowercase()
                continue
            }
            when (section) {
                "general" -> {
                    if (line.startsWith("update-url", ignoreCase = true)) {
                        updateUrl = line.substringAfter("=").trim()
                    }
                }
                "proxy" -> {
                    val name = line.substringBefore("=").trim()
                    val rhs = line.substringAfter("=").trim()
                    val parts = rhs.split(',').map { it.trim() }
                    if (name.isNotEmpty() && parts.size >= 3) {
                        val type = parts[0]
                        val host = parts[1]
                        val port = parts[2].toIntOrNull() ?: continue
                        proxies += ProxyEndpoint(name, type, host, port)
                    }
                }
                "proxy group" -> {
                    val name = line.substringBefore("=").trim()
                    if (!name.equals("PROXY", ignoreCase = true)) continue
                    val rhs = line.substringAfter("=").trim()
                    groupNames = rhs.split(',')
                        .map { it.trim() }
                        .drop(1)
                        .takeWhile { !it.contains("=") }
                }
            }
        }
        return ParsedConf(updateUrl, proxies, groupNames)
    }
}
