package wlp.car.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.InetSocketAddress
import java.net.Socket
import wlp.car.config.ProxyEndpoint
import wlp.car.orch.ProbePort

fun interface Connector {
    fun connect(host: String, port: Int, timeoutMs: Int): Boolean
}

class Reachability(
    private val timeoutMs: Int = 5_000,
    private val connector: Connector = Connector { host, port, timeout ->
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeout)
                true
            }
        } catch (_: Exception) {
            false
        }
    },
) : ProbePort {
    override suspend fun anyReachable(endpoints: List<ProxyEndpoint>): Boolean {
        for (endpoint in endpoints) {
            if (connector.connect(endpoint.host, endpoint.port, timeoutMs)) return true
        }
        return false
    }

    companion object {
        /**
         * Probe that prefers a non-VPN network so Direct reachability works while WLP split tunnel
         * (or Direct tunnel) is up.
         */
        fun forContext(context: Context, timeoutMs: Int = 5_000): Reachability {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            return Reachability(
                timeoutMs = timeoutMs,
                connector =
                    Connector { host, port, timeout ->
                        val network = WanNetworks.pick(cm)?.first ?: pickUnderlyingNetwork(cm)
                        try {
                            Socket().use { socket ->
                                if (network != null) {
                                    network.bindSocket(socket)
                                }
                                socket.connect(InetSocketAddress(host, port), timeout)
                                true
                            }
                        } catch (_: Exception) {
                            false
                        }
                    },
            )
        }

        private fun pickUnderlyingNetwork(cm: ConnectivityManager?): Network? {
            if (cm == null) return null
            val networks = cm.allNetworks
            var fallback: Network? = null
            for (network in networks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    continue
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                ) {
                    return network
                }
                fallback = network
            }
            return fallback ?: cm.activeNetwork
        }
    }
}
