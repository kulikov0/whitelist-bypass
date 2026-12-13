package wlp.car.wlp

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.delay

sealed class HubCallError(message: String) : Exception(message) {
    class Missing : HubCallError("hub client missing")
    class Session : HubCallError("hub session conflict")
    class Timeout : HubCallError("hub call timeout")
    class Network : HubCallError("hub network error")
    class Failed : HubCallError("hub call failed")
}

data class HubCallReply(val link: String?)

fun interface HubCallTransport {
    fun post(bodyJson: String): Pair<Int, String>
}

class HubCallClient(
    private val subId: String,
    private val transport: HubCallTransport = HttpHubCallTransport(),
    private val waitLimitMs: Long = 90_000L,
    private val pauseMs: Long = 2_000L,
) {
    suspend fun create(): String {
        val deadline = System.currentTimeMillis() + waitLimitMs
        while (true) {
            val reply = request()
            val link = reply.link?.trim()
            if (link != null && link.startsWith("https://")) {
                return link
            }
            if (System.currentTimeMillis() >= deadline) {
                throw HubCallError.Timeout()
            }
            delay(pauseMs)
        }
    }

    fun requestOnce(): HubCallReply = request()

    private fun request(): HubCallReply {
        val body = """{"sub_id":"${escapeJson(subId)}"}"""
        val (code, raw) =
            try {
                transport.post(body)
            } catch (_: Exception) {
                throw HubCallError.Network()
            }
        return when (code) {
            404 -> throw HubCallError.Missing()
            409 -> throw HubCallError.Session()
            200 -> {
                if (!jsonBool(raw, "ok")) throw HubCallError.Failed()
                HubCallReply(jsonString(raw, "link"))
            }
            else -> throw HubCallError.Failed()
        }
    }

    companion object {
        fun escapeJson(value: String): String =
            buildString(value.length + 8) {
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
            }

        fun jsonBool(raw: String, key: String): Boolean {
            val re = Regex(""""$key"\s*:\s*(true|false)""")
            return re.find(raw)?.groupValues?.get(1) == "true"
        }

        fun jsonString(raw: String, key: String): String? {
            val re = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val m = re.find(raw) ?: return null
            return m.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .trim()
                .takeIf { it.isNotEmpty() }
        }
    }
}

class HttpHubCallTransport(
    private val endpoint: String = "https://ruserverhub.ru/exit/call",
    private val opener: wlp.car.hub.UrlOpener = wlp.car.hub.DefaultUrlOpener,
) : HubCallTransport {
    override fun post(bodyJson: String): Pair<Int, String> {
        val conn =
            opener.open(endpoint).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(bodyJson) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text =
                stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() } }
                    .orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}
