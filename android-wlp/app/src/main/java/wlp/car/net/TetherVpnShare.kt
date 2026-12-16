package wlp.car.net

import android.content.Context
import android.util.Log
import java.net.NetworkInterface
import wlp.car.prefs.Prefs

/**
 * Routes hotspot clients through tun0 (VPN) or leaves them on carrier WAN.
 * Needs Magisk/su on Teyes CC3. Without root, Android already keeps hotspot off VPN.
 *
 * Fail-open: rules apply only while share pref is on and tun0 is up; otherwise clear.
 */
object TetherVpnShare {
    private const val TAG = "WlpShare"
    const val FILTER_CHAIN = "WLP_SHARE"
    const val NAT_CHAIN = "WLP_SHARE_NAT"

    enum class Decision {
        Clear,
        Apply,
    }

    @Volatile
    private var lastApplied: String = ""

    fun decide(
        share: Boolean,
        tunUp: Boolean,
        apIfaces: List<String>,
        tunnelStable: Boolean = tunUp,
    ): Decision =
        if (share && tunUp && tunnelStable && apIfaces.isNotEmpty()) {
            Decision.Apply
        } else {
            Decision.Clear
        }

    fun buildShareScript(
        apIfaces: List<String>,
        wanIfaces: List<String>,
    ): String =
        buildString {
            append("set -e; ")
            append("echo 1 >/proc/sys/net/ipv4/ip_forward; ")
            append("iptables -t filter -N $FILTER_CHAIN 2>/dev/null || true; ")
            append("iptables -t filter -F $FILTER_CHAIN; ")
            append(
                "iptables -t filter -C FORWARD -j $FILTER_CHAIN 2>/dev/null || " +
                    "iptables -t filter -I FORWARD 1 -j $FILTER_CHAIN; ",
            )
            append("iptables -t nat -N $NAT_CHAIN 2>/dev/null || true; ")
            append("iptables -t nat -F $NAT_CHAIN; ")
            append(
                "iptables -t nat -C POSTROUTING -j $NAT_CHAIN 2>/dev/null || " +
                    "iptables -t nat -I POSTROUTING 1 -j $NAT_CHAIN; ",
            )
            append("iptables -t nat -A $NAT_CHAIN -o tun0 -j MASQUERADE; ")
            for (apIface in apIfaces) {
                append("iptables -t filter -A $FILTER_CHAIN -i $apIface -o tun0 -j ACCEPT; ")
                append(
                    "iptables -t filter -A $FILTER_CHAIN -i tun0 -o $apIface " +
                        "-m state --state RELATED,ESTABLISHED -j ACCEPT; ",
                )
                for (wan in wanIfaces) {
                    if (wan == apIface || wan == "tun0") continue
                    append("iptables -t filter -A $FILTER_CHAIN -i $apIface -o $wan -j DROP; ")
                }
            }
        }

    fun apply(context: Context, tunnelStable: Boolean = ifaceUp("tun0")) {
        val share = Prefs.shareVpnToHotspot(context)
        val ap = findApIfaces()
        val tunUp = ifaceUp("tun0")
        val decision = decide(share, tunUp, ap, tunnelStable = tunnelStable)
        val key = "$decision|${ap.sorted().joinToString(",")}|tun=$tunUp|stable=$tunnelStable|share=$share"
        if (key == lastApplied) return
        lastApplied = key

        if (decision == Decision.Clear) {
            clearRules()
            Log.i(
                TAG,
                "share=off-or-idle ap=${ap.joinToString(",").ifEmpty { "none" }} tun=$tunUp stable=$tunnelStable",
            )
            return
        }

        val res = su(buildShareScript(ap, findWanIfaces()))
        Log.i(
            TAG,
            "share=on ap=${ap.joinToString(",")} exit=${res.exit} ${res.out.take(200)}",
        )
        if (res.exit != 0) {
            lastApplied = ""
        }
    }

    fun clear() {
        lastApplied = ""
        clearRules()
    }

    private fun clearRules() {
        su(
            "iptables -t filter -F $FILTER_CHAIN 2>/dev/null || true; " +
                "iptables -t nat -F $NAT_CHAIN 2>/dev/null || true",
        )
    }

    fun findApIfaces(): List<String> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .mapNotNull { nif ->
                val name = nif.name
                if (WanNetwork.isTetherIface(name)) return@mapNotNull name
                val softAp =
                    nif.inetAddresses.toList().any { addr ->
                        WanNetwork.isSoftApAddress(addr.hostAddress)
                    }
                if (softAp) name else null
            }
            .distinct()

    private fun findWanIfaces(): List<String> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .map { it.name }
            .filter { name ->
                !WanNetwork.isTetherIface(name) &&
                    name != "tun0" &&
                    !NetworkInterface.getByName(name)?.inetAddresses?.toList().orEmpty().any {
                        WanNetwork.isSoftApAddress(it.hostAddress)
                    }
            }

    private fun ifaceUp(name: String): Boolean =
        runCatching {
            val nif = NetworkInterface.getByName(name) ?: return false
            nif.isUp
        }.getOrDefault(false)

    private data class SuResult(val exit: Int, val out: String)

    private fun su(script: String): SuResult {
        return try {
            val proc =
                ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true)
                    .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            SuResult(code, out)
        } catch (t: Throwable) {
            Log.w(TAG, "su failed: ${t.message}")
            SuResult(-1, t.message ?: "su missing")
        }
    }
}
