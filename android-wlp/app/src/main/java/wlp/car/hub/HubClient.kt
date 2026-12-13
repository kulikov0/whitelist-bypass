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

/** Prefer the VPN Network so hub HTTP works while wlp.car is excluded from the TUN. */
class VpnPreferUrlOpener(private val context: Context) : UrlOpener {
    override fun open(url: String): HttpURLConnection {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val vpn =
            cm?.allNetworks?.firstOrNull { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
        val conn = if (vpn != null) vpn.openConnection(URL(url)) else URL(url).openConnection()
        return conn as HttpURLConnection
    }
}

class HttpHubClient(
    private val opener: UrlOpener = DefaultUrlOpener,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 12_000,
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
            if (code !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
