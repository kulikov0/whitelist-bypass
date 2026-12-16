package wlp.car.hub

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.URL

fun interface HubClient {
    fun fetchText(url: String): String?
}

fun interface UrlOpener {
    fun open(url: String): HttpURLConnection
}

object DefaultUrlOpener : UrlOpener {
    override fun open(url: String): HttpURLConnection =
        URL(url).openConnection() as HttpURLConnection
}

/**
 * Prefer the VPN Network when present. If bind is refused (EPERM while app was
 * VPN-excluded), fall back to the default stack.
 */
class VpnPreferUrlOpener(private val context: Context) : UrlOpener {
    override fun open(url: String): HttpURLConnection {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val vpn =
            cm?.allNetworks?.firstOrNull { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
        if (vpn != null) {
            try {
                return vpn.openConnection(URL(url)) as HttpURLConnection
            } catch (t: Exception) {
                android.util.Log.w("WlpHub", "vpn bind failed, fallback default: ${t.message}")
            }
        }
        return URL(url).openConnection() as HttpURLConnection
    }
}

class HttpHubClient(
    private val opener: UrlOpener = DefaultUrlOpener,
    private val connectTimeoutMs: Int = 2_500,
    private val readTimeoutMs: Int = 4_000,
) : HubClient {
    override fun fetchText(url: String): String? {
        return try {
            val connection =
                opener.open(url).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                }
            val code = connection.responseCode
            if (code !in 200..299) {
                android.util.Log.w(TAG, "hub HTTP $code for $url")
                return null
            }
            connection.inputStream.bufferedReader().use { it.readText() }.takeIf { it.isNotBlank() }
        } catch (t: Exception) {
            android.util.Log.w(TAG, "hub fetch failed $url: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "WlpHub"
    }
}
