package wlp.car.net

enum class WanTransport {
    CELLULAR,
    ETHERNET,
    WIFI,
    OTHER,
}

data class WanCandidate(
    val name: String,
    val index: Int,
    val transport: WanTransport,
    val hasInternet: Boolean,
    val validated: Boolean,
    val notVpn: Boolean,
)

object WanNetwork {
    fun isTetherIface(name: String): Boolean {
        val n = name.lowercase()
        if (n.contains("tether") || n.contains("softap") || n.contains("rndis")) return true
        if (n.matches(Regex("ap\\d*"))) return true
        if (n.matches(Regex("swlan\\d*"))) return true
        // MTK dual-wlan: wlan1 SoftAP. Unisoc CC3 SoftAP often reuses wlan0.
        if (n == "wlan1") return true
        return false
    }

    /** SoftAP on wlan0 (Unisoc): host address 192.168.43.1 / similar AP pools. */
    fun isSoftApAddress(hostAddress: String?): Boolean {
        if (hostAddress.isNullOrBlank()) return false
        val ip = hostAddress.substringBefore('%')
        return ip == "192.168.43.1" ||
            ip.startsWith("192.168.42.") ||
            ip.startsWith("192.168.44.")
    }

    fun pick(candidates: List<WanCandidate>): WanCandidate? {
        val ok =
            candidates.filter {
                it.notVpn && it.hasInternet && !isTetherIface(it.name)
            }
        return ok.firstOrNull { it.transport == WanTransport.CELLULAR }
            ?: ok.firstOrNull { it.transport == WanTransport.ETHERNET }
            ?: ok.firstOrNull { it.transport == WanTransport.WIFI && it.validated }
            ?: ok.firstOrNull { it.validated }
            ?: ok.firstOrNull()
    }
}
