package wlp.car.direct

import android.content.Context
import android.net.VpnService
import android.util.Log

class RealLibboxGateway(
    private val context: Context,
) : LibboxGateway {
    @Volatile
    private var started = false

    override fun start(json: String): Boolean {
        stop()
        val prepare = VpnService.prepare(context)
        if (prepare != null) {
            Log.w(TAG, "vpn_permission_needed")
            return false
        }
        DirectVpnService.ensureLibboxSetup(context)
        val ok = DirectVpnService.requestStart(context.applicationContext, json, timeoutMs = 20_000L)
        started = ok
        if (!ok) {
            Log.e(TAG, "libbox start failed: ${DirectVpnService.lastError()}")
        }
        return ok
    }

    override fun stop() {
        if (!started && !DirectVpnService.isRunning()) {
            DirectVpnService.requestStop(context.applicationContext)
            return
        }
        DirectVpnService.requestStop(context.applicationContext)
        started = false
    }

    companion object {
        private const val TAG = "RealLibboxGateway"
    }
}
