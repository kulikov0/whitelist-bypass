package wlp.car.orch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import wlp.car.prefs.Prefs

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs.wlpEnabled(context)) {
            OrchestratorService.appendLog("boot: wlp_enabled=false, skip")
            return
        }
        OrchestratorService.start(context.applicationContext)
    }
}
