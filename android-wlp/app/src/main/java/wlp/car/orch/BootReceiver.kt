package wlp.car.orch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import wlp.car.prefs.Prefs

/**
 * Starts orchestrator after boot only when WLP is enabled.
 * WAN readiness is gated inside OrchestratorService (no SoftAP/wifi/airplane writes).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.wlpEnabled(context)) {
            OrchestratorService.appendLog("boot: wlp_enabled=false, skip")
            return
        }
        OrchestratorService.appendLog("boot: start (WAN gate in orchestrator)")
        OrchestratorService.start(context.applicationContext)
    }
}
