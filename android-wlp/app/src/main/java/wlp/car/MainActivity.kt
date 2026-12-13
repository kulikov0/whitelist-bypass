package wlp.car

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import wlp.car.orch.OrchestratorService

class MainActivity : AppCompatActivity() {
    private lateinit var statusView: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresh =
        object : Runnable {
            override fun run() {
                statusView.text =
                    buildString {
                        append(getString(R.string.app_name))
                        append('\n')
                        append("mode=")
                        append(OrchestratorService.status.name.lowercase())
                        append('\n')
                        append("source=")
                        append(OrchestratorService.source.name.lowercase())
                        val extra = OrchestratorService.detail
                        if (extra.isNotBlank() && extra != "source=${OrchestratorService.source.name.lowercase()}") {
                            append('\n')
                            append(extra)
                        }
                    }
                handler.postDelayed(this, 1000)
            }
        }

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                OrchestratorService.start(this)
            } else {
                OrchestratorService.detail = "vpn_permission_needed"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 96, 48, 48)
            }
        statusView = TextView(this).apply { textSize = 28f }
        root.addView(statusView)
        root.addView(
            actionButton("Reconnect") {
                ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_RECONNECT) }
            },
        )
        root.addView(
            actionButton("Force Direct") {
                ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_FORCE_DIRECT) }
            },
        )
        root.addView(
            actionButton("Force WLP") {
                ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_FORCE_WLP) }
            },
        )
        root.addView(
            actionButton("Auto") {
                ensureVpnThen { OrchestratorService.send(this, OrchestratorService.ACTION_CLEAR_FORCE) }
            },
        )
        setContentView(root)
        ensureVpnThen { OrchestratorService.start(this) }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun ensureVpnThen(block: () -> Unit) {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermission.launch(prepare)
        } else {
            block()
        }
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }
}
