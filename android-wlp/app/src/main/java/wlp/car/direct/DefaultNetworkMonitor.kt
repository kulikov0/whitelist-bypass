package wlp.car.direct

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import io.nekohasekai.libbox.InterfaceUpdateListener

/**
 * Forwards default-network changes to libbox.
 * Listener is process-wide; only one CommandServer should register at a time.
 */
object DefaultNetworkMonitor {
    @Volatile
    private var listener: InterfaceUpdateListener? = null

    @Volatile
    private var registered = false

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyDefault(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                notifyDefault(network)
            }

            override fun onLost(network: Network) {
                listener?.updateDefaultInterface("", -1, false, false)
            }
        }

    fun setListener(
        connectivity: ConnectivityManager,
        next: InterfaceUpdateListener?,
    ) {
        listener = next
        if (next == null) {
            if (registered) {
                runCatching { connectivity.unregisterNetworkCallback(callback) }
                registered = false
            }
            return
        }
        if (!registered) {
            val request =
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
            if (Build.VERSION.SDK_INT >= 24) {
                connectivity.registerDefaultNetworkCallback(callback)
            } else {
                connectivity.registerNetworkCallback(request, callback)
            }
            registered = true
        }
        connectivity.activeNetwork?.let { notifyDefault(it) }
    }

    private fun notifyDefault(network: Network) {
        val l = listener ?: return
        // Name/index filled later via getInterfaces; tell core default changed.
        l.updateDefaultInterface("default", 0, false, false)
    }
}
