package wlp.car.hub

import java.net.HttpURLConnection
import java.net.URL

fun interface HubClient {
    fun fetchText(url: String): String?
}

class HttpHubClient(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 12_000,
) : HubClient {
    override fun fetchText(url: String): String? {
        return try {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            connection.inputStream.bufferedReader().use { it.readText() }.takeIf {
                connection.responseCode in 200..299 && it.isNotBlank()
            }
        } catch (_: Exception) {
            null
        }
    }
}
