package wlp.car.wlp

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
/**
 * Starts librelay.so as vk-headless-joiner and feeds join params on READY.
 */
class HeadlessJoiner(
    private val context: Context,
    private val socksPort: Int = 1081,
    private val socksUser: String = "wlp",
    private val socksPass: String = "wlp",
    private val wsPort: Int = 8766,
) {
    private var process: Process? = null
    private var thread: Thread? = null
    private var stdin: BufferedWriter? = null
    private val connected = AtomicBoolean(false)

    fun start(joinLink: String, timeoutMs: Long = 90_000L): Boolean {
        stop()
        val relayBin = File(context.applicationInfo.nativeLibraryDir, "librelay.so")
        if (!relayBin.exists()) {
            Log.e(TAG, "librelay.so missing at ${relayBin.absolutePath}")
            return false
        }
        val latch = CountDownLatch(1)
        connected.set(false)
        thread =
            Thread({
                try {
                    val pb =
                        ProcessBuilder(
                            relayBin.absolutePath,
                            "--mode",
                            "vk-headless-joiner",
                            "--ws-port",
                            wsPort.toString(),
                            "--socks-host",
                            "127.0.0.1",
                            "--socks-port",
                            socksPort.toString(),
                            "--socks-user",
                            socksUser,
                            "--socks-pass",
                            socksPass,
                        )
                    pb.redirectErrorStream(true)
                    val proc = pb.start()
                    process = proc
                    stdin = BufferedWriter(OutputStreamWriter(proc.outputStream))
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        Log.d(TAG, line)
                        when {
                            line.startsWith("RESOLVE:") -> {
                                val host = line.removePrefix("RESOLVE:")
                                val ip =
                                    try {
                                        val all = InetAddress.getAllByName(host)
                                        (all.firstOrNull { it is Inet4Address } ?: all.first())
                                            .hostAddress
                                            .orEmpty()
                                    } catch (_: Exception) {
                                        ""
                                    }
                                writeStdin(ip)
                            }
                            line.startsWith("STATUS:") -> {
                                val status = line.removePrefix("STATUS:")
                                when {
                                    status == "READY" -> {
                                        val escaped = HubCallClient.escapeJson(joinLink)
                                        val params =
                                            """{"joinLink":"$escaped","displayName":"WLP","vp8Fps":5,"vp8Batch":1,"dualTrack":false,"reliable":false}"""
                                        writeStdin("JOIN:$params")
                                    }
                                    status == "TUNNEL_CONNECTED" -> {
                                        connected.set(true)
                                        latch.countDown()
                                    }
                                }
                            }
                            line.contains("TUNNEL_CONNECTED") || line.contains("CONNECTED") -> {
                                connected.set(true)
                                latch.countDown()
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "headless joiner failed", t)
                } finally {
                    latch.countDown()
                }
            }, "wlp-headless").also { it.start() }

        return latch.await(timeoutMs, TimeUnit.MILLISECONDS) && connected.get()
    }

    fun stop() {
        runCatching {
            process?.destroy()
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                process?.waitFor(1, TimeUnit.SECONDS)
                process?.destroyForcibly()
            }
        }
        process = null
        runCatching { stdin?.close() }
        stdin = null
        thread?.interrupt()
        thread = null
        connected.set(false)
    }

    private fun writeStdin(line: String) {
        try {
            stdin?.write(line)
            stdin?.newLine()
            stdin?.flush()
        } catch (t: Throwable) {
            Log.w(TAG, "stdin write failed: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "HeadlessJoiner"
    }
}
