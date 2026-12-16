package wlp.car

import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import wlp.car.net.TetherVpnShare
import wlp.car.orch.OrchestratorService
import wlp.car.prefs.Prefs
import wlp.car.ui.StatusCopy
import wlp.car.ui.StatusDot

class MainActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastLogCount = -1
    private var bindingUi = false
    private val refresh =
        object : Runnable {
            override fun run() {
                bindStatus()
                handler.postDelayed(this, 500)
            }
        }

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                if (Prefs.wlpEnabled(this)) {
                    OrchestratorService.start(this)
                }
            } else {
                OrchestratorService.lastError = "vpn_permission_needed"
                OrchestratorService.appendLog("vpn permission denied")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<MaterialButton>(R.id.reconnect).setOnClickListener {
            if (!Prefs.wlpEnabled(this)) return@setOnClickListener
            ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_RECONNECT) }
        }
        val masterSwitch = findViewById<MaterialSwitch>(R.id.wlpEnabledSwitch)
        masterSwitch.isChecked = Prefs.wlpEnabled(this)
        updateMasterHint(masterSwitch.isChecked)
        applyControlsEnabled(masterSwitch.isChecked)
        masterSwitch.setOnCheckedChangeListener { _, checked ->
            if (bindingUi) return@setOnCheckedChangeListener
            Prefs.setWlpEnabled(this, checked)
            updateMasterHint(checked)
            applyControlsEnabled(checked)
            if (checked) {
                OrchestratorService.appendLog("wlp_enabled=true")
                ensureVpnThen { OrchestratorService.start(this) }
            } else {
                OrchestratorService.appendLog("wlp_enabled=false → stop")
                OrchestratorService.send(this, OrchestratorService.ACTION_STOP)
                Thread { TetherVpnShare.clear() }.start()
            }
        }
        val shareSwitch = findViewById<MaterialSwitch>(R.id.shareVpnSwitch)
        shareSwitch.isChecked = Prefs.shareVpnToHotspot(this)
        updateShareHint(shareSwitch.isChecked)
        shareSwitch.setOnCheckedChangeListener { _, checked ->
            if (bindingUi) return@setOnCheckedChangeListener
            Prefs.setShareVpnToHotspot(this, checked)
            updateShareHint(checked)
            OrchestratorService.appendLog(
                if (checked) "share vpn: hotspot через туннель" else "share vpn: hotspot через оператора",
            )
            Thread { TetherVpnShare.apply(applicationContext) }.start()
        }
        val group = findViewById<MaterialButtonToggleGroup>(R.id.modeGroup)
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (bindingUi || !isChecked) return@addOnButtonCheckedListener
            if (!Prefs.wlpEnabled(this)) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.modeAuto ->
                    ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_CLEAR_FORCE) }
                R.id.modeDirect ->
                    ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_FORCE_DIRECT) }
                R.id.modeWlp ->
                    ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_FORCE_WLP) }
            }
        }
        if (Prefs.wlpEnabled(this)) {
            ensureVpnThen { OrchestratorService.start(this) }
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun bindStatus() {
        val enabled = Prefs.wlpEnabled(this)
        val facts = OrchestratorService.facts
        if (!enabled) {
            findViewById<TextView>(R.id.headline).text = "Штатная сеть"
            findViewById<TextView>(R.id.reason).text = "Обход выключен"
            findViewById<TextView>(R.id.configValue).text = "—"
            findViewById<TextView>(R.id.forceValue).text = "—"
            findViewById<TextView>(R.id.errorValue).text = "—"
            findViewById<View>(R.id.statusDot).setBackgroundResource(R.drawable.bg_status_dot_idle)
        } else {
            val copy =
                StatusCopy.of(
                    OrchestratorService.status,
                    OrchestratorService.source,
                    Prefs.forceMode(this),
                    OrchestratorService.lastError,
                )
            findViewById<TextView>(R.id.headline).text =
                when (OrchestratorService.activity) {
                    wlp.car.orch.RuntimeActivity.WAITING_WAN -> "Ждёт WAN"
                    wlp.car.orch.RuntimeActivity.STARTING -> "Подключение"
                    else -> copy.headline
                }
            findViewById<TextView>(R.id.reason).text =
                OrchestratorService.detail.ifBlank { copy.reason }
            findViewById<TextView>(R.id.configValue).text = copy.configLabel
            findViewById<TextView>(R.id.forceValue).text = copy.forceLabel
            findViewById<TextView>(R.id.errorValue).text = copy.errorLabel
            findViewById<View>(R.id.statusDot).setBackgroundResource(
                when (copy.dot) {
                    StatusDot.GREEN -> R.drawable.bg_status_dot_green
                    StatusDot.BLUE -> R.drawable.bg_status_dot_blue
                    StatusDot.GRAY -> R.drawable.bg_status_dot_idle
                    StatusDot.RED -> R.drawable.bg_status_dot_red
                },
            )
        }
        findViewById<TextView>(R.id.activityValue).text =
            if (enabled) facts.activityLabel else "выключен"
        findViewById<TextView>(R.id.wanValue).text = facts.wanLabel
        findViewById<TextView>(R.id.softApValue).text = facts.softApLabel
        findViewById<TextView>(R.id.tunValue).text = facts.tunLabel
        findViewById<TextView>(R.id.shareStatusValue).text = facts.shareLabel
        val masterSwitch = findViewById<MaterialSwitch>(R.id.wlpEnabledSwitch)
        if (masterSwitch.isChecked != enabled) {
            bindingUi = true
            masterSwitch.isChecked = enabled
            bindingUi = false
        }
        updateMasterHint(enabled)
        applyControlsEnabled(enabled)
        val group = findViewById<MaterialButtonToggleGroup>(R.id.modeGroup)
        val want =
            when (Prefs.forceMode(this)) {
                "direct" -> R.id.modeDirect
                "wlp" -> R.id.modeWlp
                else -> R.id.modeAuto
            }
        if (group.checkedButtonId != want) {
            bindingUi = true
            group.check(want)
            bindingUi = false
        }
        val shareSwitch = findViewById<MaterialSwitch>(R.id.shareVpnSwitch)
        val shareWant = Prefs.shareVpnToHotspot(this)
        if (shareSwitch.isChecked != shareWant) {
            bindingUi = true
            shareSwitch.isChecked = shareWant
            bindingUi = false
        }
        updateShareHint(shareWant)
        val lines = OrchestratorService.logSnapshot()
        if (lines.size != lastLogCount) {
            lastLogCount = lines.size
            val logView = findViewById<TextView>(R.id.logView)
            logView.text = lines.joinToString("\n")
            findViewById<ScrollView>(R.id.logScroll).post {
                findViewById<ScrollView>(R.id.logScroll).fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    private fun applyControlsEnabled(enabled: Boolean) {
        findViewById<MaterialButton>(R.id.reconnect).isEnabled = enabled
        findViewById<MaterialButtonToggleGroup>(R.id.modeGroup).isEnabled = enabled
        findViewById<MaterialButton>(R.id.modeAuto).isEnabled = enabled
        findViewById<MaterialButton>(R.id.modeDirect).isEnabled = enabled
        findViewById<MaterialButton>(R.id.modeWlp).isEnabled = enabled
        findViewById<MaterialSwitch>(R.id.shareVpnSwitch).isEnabled = enabled
    }

    private fun updateMasterHint(enabled: Boolean) {
        findViewById<TextView>(R.id.wlpEnabledHint).text =
            if (enabled) {
                "Обход по правилам хаба"
            } else {
                "Штатная сеть, без туннеля"
            }
    }

    private fun updateShareHint(share: Boolean) {
        findViewById<TextView>(R.id.shareVpnHint).text =
            if (share) {
                "Точка доступа идёт через туннель (нужен Magisk)"
            } else {
                "Точка доступа: интернет оператора, VPN только на ГУ"
            }
    }

    private fun ensureVpnThen(block: () -> Unit) {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermission.launch(prepare)
        } else {
            block()
        }
    }
}
