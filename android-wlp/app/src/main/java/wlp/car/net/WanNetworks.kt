package wlp.car.net

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.NetworkInterface

object WanNetworks {
    /** True when there is a non-AP upstream suitable for Direct/WLP. */
    fun hasUsableWan(cm: ConnectivityManager): Boolean = pick(cm) != null

    fun softApUp(): Boolean = TetherVpnShare.findApIfaces().isNotEmpty()

    /**
     * SoftAP without cellular/ethernet: do not raise VPN (ADB over HU hotspot).
     * SoftAP + healthy cell/eth: VPN allowed.
     */
    fun mayStartVpn(cm: ConnectivityManager): Boolean =
        mayStartVpn(pick(cm)?.second, softApUp = softApUp())

    fun mayStartVpn(wan: WanCandidate?, softApUp: Boolean): Boolean {
        if (wan == null) return false
        if (!softApUp) return true
        return wan.transport == WanTransport.CELLULAR || wan.transport == WanTransport.ETHERNET
    }

    fun pick(cm: ConnectivityManager): Pair<Network, WanCandidate>? {
        val scored = mutableListOf<Pair<Network, WanCandidate>>()
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            val link = cm.getLinkProperties(network) ?: continue
            val name = link.interfaceName ?: continue
            if (WanNetwork.isTetherIface(name)) continue
            val softApAddr =
                link.linkAddresses.any { la ->
                    WanNetwork.isSoftApAddress(la.address.hostAddress)
                }
            if (softApAddr) continue
            val nif =
                try {
                    NetworkInterface.getByName(name)
                } catch (_: Exception) {
                    null
                }
            val transport =
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> WanTransport.CELLULAR
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> WanTransport.ETHERNET
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WanTransport.WIFI
                    else -> WanTransport.OTHER
                }
            val cand =
                WanCandidate(
                    name = name,
                    index = nif?.index ?: 0,
                    transport = transport,
                    hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    notVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            scored += network to cand
        }
        val chosen = WanNetwork.pick(scored.map { it.second }) ?: return null
        return scored.firstOrNull { it.second.name == chosen.name }
    }
}
