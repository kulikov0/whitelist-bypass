package wlp.car.orch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import wlp.car.MainActivity
import wlp.car.R
import wlp.car.config.AssetReader
import wlp.car.config.ConfigSource
import wlp.car.config.ConfigStore
import wlp.car.config.ResolvedConfig
import wlp.car.hub.HttpHubClient
import wlp.car.net.Reachability
import wlp.car.prefs.Prefs

class OrchestratorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null

    private lateinit var machine: ModeMachine
    private var lastConfig: ResolvedConfig? = null
    private var lastSource: ConfigSource = ConfigSource.BUNDLE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val direct = DebugDirectPort { Prefs.fakeDirectOk(this) }
        val wlp = DebugWlpPort()
        machine = ModeMachine(direct, wlp, Reachability())
        status = machine.mode
        source = lastSource
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                loopJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECONNECT -> Unit
            ACTION_FORCE_DIRECT -> Prefs.setForceMode(this, "direct")
            ACTION_FORCE_WLP -> {
                Prefs.setForceMode(this, "wlp")
                Prefs.setFakeDirectOk(this, false)
            }
            ACTION_CLEAR_FORCE -> {
                Prefs.setForceMode(this, "")
                Prefs.setFakeDirectOk(this, true)
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification(machine.mode))
        if (loopJob?.isActive != true) {
            loopJob = scope.launch { runLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        while (scope.isActive) {
            val conf = resolveConfig()
            lastConfig = conf
            lastSource = conf.source
            source = conf.source
            when (Prefs.forceMode(this)) {
                "direct" -> Prefs.setFakeDirectOk(this, true)
                "wlp" -> Prefs.setFakeDirectOk(this, false)
            }
            val mode = machine.tick(conf)
            status = mode
            detail = "source=${conf.source.name.lowercase()}"
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(mode))
            val waitMs = if (mode == Mode.WLP) 15_000L else 30_000L
            delay(waitMs)
        }
    }

    private suspend fun resolveConfig(): ResolvedConfig {
        val cache = File(filesDir, "config-cache")
        val assets = AssetReader { name ->
            try {
                assets.open(name).bufferedReader().use { it.readText() }
            } catch (_: Exception) {
                null
            }
        }
        val store = ConfigStore(HttpHubClient(), cache, assets, Prefs.slug(this))
        return try {
            store.resolve()
        } catch (_: Exception) {
            ResolvedConfig(
                clientConf = """
                    [Proxy]
                    NodeA = vless,127.0.0.1,9,password=x,encryption=none,tls=true
                    [Proxy Group]
                    PROXY = fallback, NodeA, interval=300, timeout=5
                """.trimIndent(),
                proxyRoutes = "# empty\n",
                source = ConfigSource.BUNDLE,
            )
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "WLP", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(mode: Mode): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("mode=${mode.name.lowercase()} source=${source.name.lowercase()}")
            .setSmallIcon(R.drawable.ic_power)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "wlp_orch"
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "wlp.car.STOP"
        const val ACTION_RECONNECT = "wlp.car.RECONNECT"
        const val ACTION_FORCE_DIRECT = "wlp.car.FORCE_DIRECT"
        const val ACTION_FORCE_WLP = "wlp.car.FORCE_WLP"
        const val ACTION_CLEAR_FORCE = "wlp.car.CLEAR_FORCE"

        @Volatile
        var status: Mode = Mode.OFFLINE

        @Volatile
        var source: ConfigSource = ConfigSource.BUNDLE

        @Volatile
        var detail: String = ""

        fun start(context: Context) {
            val intent = Intent(context, OrchestratorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun send(context: Context, action: String) {
            val intent = Intent(context, OrchestratorService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

private class DebugDirectPort(
    private val ok: () -> Boolean,
) : DirectPort {
    override suspend fun start(conf: String): Boolean = ok()
    override suspend fun stop() {}
}

private class DebugWlpPort : WlpPort {
    override suspend fun start(routes: String): Boolean = true
    override suspend fun stop() {}
}
