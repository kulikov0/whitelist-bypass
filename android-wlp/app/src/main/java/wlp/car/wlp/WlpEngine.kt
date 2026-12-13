package wlp.car.wlp

import android.content.Context
import android.net.VpnService
import android.util.Log
import wlp.car.direct.LibboxGateway
import wlp.car.direct.RealLibboxGateway
import wlp.car.hub.VpnPreferUrlOpener
import wlp.car.orch.WlpPort
import wlp.car.prefs.Prefs

class WlpEngine(
    private val context: Context,
    private val gateway: LibboxGateway = RealLibboxGateway(context),
) : WlpPort {
    private val joiner = HeadlessJoiner(context)
    @Volatile
    private var running = false

    override suspend fun start(routes: String): Boolean {
        stop()
        val prepare = VpnService.prepare(context)
        if (prepare != null) {
            Log.w(TAG, "vpn_permission_needed")
            return false
        }

        val parsed =
            try {
                ParsedProxyRoutes.parse(routes)
            } catch (t: Throwable) {
                Log.e(TAG, "proxy routes rejected: ${t.message}")
                return false
            }

        val slug = Prefs.slug(context)
        val link =
            try {
                HubCallClient(
                    subId = slug,
                    transport = HttpHubCallTransport(opener = VpnPreferUrlOpener(context)),
                ).create()
            } catch (t: Throwable) {
                Log.e(TAG, "hub call failed: ${t.message}")
                wlp.car.orch.OrchestratorService.lastError = t.message ?: "hub call failed"
                wlp.car.orch.OrchestratorService.appendLog("hub call: ${t.message}")
                return false
            }

        if (!joiner.start(link)) {
            Log.e(TAG, "headless join failed")
            wlp.car.orch.OrchestratorService.lastError = "headless join failed"
            wlp.car.orch.OrchestratorService.appendLog("headless join failed")
            joiner.stop()
            return false
        }

        val json =
            try {
                WlpSingBox.toSingBoxJson(parsed)
            } catch (t: Throwable) {
                Log.e(TAG, "wlp sing-box json failed: ${t.message}")
                joiner.stop()
                return false
            }

        val ok = gateway.start(json)
        if (!ok) {
            Log.e(TAG, "libbox wlp start failed")
            joiner.stop()
            gateway.stop()
            return false
        }
        running = true
        return true
    }

    override suspend fun stop() {
        gateway.stop()
        joiner.stop()
        running = false
    }

    companion object {
        private const val TAG = "WlpEngine"
    }
}
