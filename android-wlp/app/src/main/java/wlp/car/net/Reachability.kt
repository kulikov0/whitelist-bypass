package wlp.car.net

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
}
