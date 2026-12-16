package wlp.car.direct

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import io.nekohasekai.libbox.InterfaceUpdateListener
import wlp.car.net.TetherVpnShare
import wlp.car.net.WanNetworks

/**
 * Pins libbox to the WAN (cell/ethernet/STA), not the hotspot.
 * Default-network callbacks fire when tethering starts; we ignore AP ifaces
 * and keep the last good WAN so the tunnel does not drop.
 */
object DefaultNetworkMonitor {
    private const val TAG = "WlpWan"

    @Volatile
    private var listener: InterfaceUpdateListener? = null

    @Volatile
    private var registered = false

    @Volatile
    private var lastName: String = ""

    @Volatile
    private var lastIndex: Int = -1

    @Volatile
    private var lastNetwork: Network? = null

    private var appContext: Context? = null
    private var cm: ConnectivityManager? = null

    var onWanChanged: ((Network?) -> Unit)? = null

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refresh()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                refresh()
            }

            override fun onLost(network: Network) {
                refresh()
            }
        }

    private val tetherReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                Log.i(TAG, "tether state changed, re-pin WAN")
                refresh()
                appContext?.let { TetherVpnShare.apply(it) }
            }
        }

    fun setListener(
        connectivity: ConnectivityManager,
        next: InterfaceUpdateListener?,
        context: Context? = null,
    ) {
        listener = next
        cm = connectivity
        if (context != null) appContext = context.applicationContext
        if (next == null) {
            unregister()
            return
        }
        if (!registered) {
            val request =
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
            connectivity.registerNetworkCallback(request, callback)
            val ctx = appContext
            if (ctx != null) {
                val filter = IntentFilter("android.net.conn.TETHER_STATE_CHANGED")
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(tetherReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    ctx.registerReceiver(tetherReceiver, filter)
                }
            }
            registered = true
        }
        refresh()
    }

    fun currentNetwork(): Network? = lastNetwork

    private fun unregister() {
        val connectivity = cm
        if (registered && connectivity != null) {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
            runCatching { appContext?.unregisterReceiver(tetherReceiver) }
            registered = false
        }
    }

    @Synchronized
    private fun refresh() {
        val connectivity = cm ?: return
        val picked = WanNetworks.pick(connectivity)
        if (picked == null) {
            if (lastIndex >= 0) {
                Log.i(TAG, "WAN lost, keep last $lastName/$lastIndex")
            }
            return
        }
        val (network, cand) = picked
        val expensive = cand.transport == wlp.car.net.WanTransport.CELLULAR
        if (cand.name != lastName || cand.index != lastIndex) {
            Log.i(TAG, "WAN ${cand.name} idx=${cand.index} type=${cand.transport}")
        }
        lastName = cand.name
        lastIndex = cand.index
        lastNetwork = network
        listener?.updateDefaultInterface(cand.name, cand.index, expensive, false)
        onWanChanged?.invoke(network)
        appContext?.let { TetherVpnShare.apply(it) }
    }
}
