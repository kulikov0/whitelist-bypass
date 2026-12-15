package wlp.car.orch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import wlp.car.MainActivity
import wlp.car.R
import wlp.car.config.AssetReader
import wlp.car.config.ConfigSource
import wlp.car.config.ConfigStore
import wlp.car.config.ResolvedConfig
import wlp.car.direct.DirectVpnEngine
import wlp.car.direct.DirectVpnService
import wlp.car.direct.RealLibboxGateway
import wlp.car.hub.HttpHubClient
import wlp.car.hub.VpnPreferUrlOpener
import wlp.car.net.Reachability
import wlp.car.net.TetherVpnShare
import wlp.car.net.WanNetworks
import wlp.car.prefs.Prefs
import wlp.car.ui.StatusCopy
import wlp.car.wlp.WlpEngine

class OrchestratorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null

    private lateinit var machine: ModeMachine
    private lateinit var directPort: DirectPort
    private lateinit var wlpPort: WlpPort
    private var lastConfig: ResolvedConfig? = null
    private var lastSource: ConfigSource = ConfigSource.BUNDLE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val gateway = RealLibboxGateway(applicationContext)
        val realDirect = DirectVpnEngine(gateway)
        directPort =
            object : DirectPort {
                override suspend fun start(conf: String): Boolean = realDirect.start(conf)

                override suspend fun stop() = realDirect.stop()

                override fun isUp(): Boolean = realDirect.isUp()
            }
        wlpPort = WlpEngine(applicationContext, gateway)
        machine = ModeMachine(directPort, wlpPort, Reachability.forContext(applicationContext))
        status = machine.mode
        source = lastSource
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                loopJob?.cancel()
                scope.launch { runCatching { shutdownEngines() } }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECONNECT,
            ACTION_FORCE_DIRECT,
            ACTION_FORCE_WLP,
            ACTION_CLEAR_FORCE,
            -> {
                when (intent.action) {
                    ACTION_FORCE_DIRECT -> Prefs.setForceMode(this, "direct")
                    ACTION_FORCE_WLP -> Prefs.setForceMode(this, "wlp")
                    ACTION_CLEAR_FORCE -> Prefs.setForceMode(this, "")
                    ACTION_RECONNECT -> machine.reset()
                }
                val previous = loopJob
                loopJob =
                    scope.launch {
                        previous?.cancelAndJoin()
                        runLoop()
                    }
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
        runCatching {
            kotlinx.coroutines.runBlocking {
                shutdownEngines()
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun shutdownEngines() {
        runCatching { wlpPort.stop() }
        runCatching { directPort.stop() }
        runCatching { TetherVpnShare.clear() }
    }

    private suspend fun runLoop() {
        val store = configStore()
        var first = true
        while (scope.isActive) {
            val cm = getSystemService(ConnectivityManager::class.java)
            if (!WanNetworks.hasUsableWan(cm)) {
                status = Mode.OFFLINE
                detail = "Нет сети для обхода"
                lastError = ""
                appendLog("wan gate: wait")
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification(Mode.OFFLINE))
                delay(5_000L)
                continue
            }
            val conf =
                try {
                    store.resolve(preferLocal = first)
                } catch (t: Exception) {
                    appendLog("config: ${t.message}")
                    lastError = t.message ?: "no config"
                    store.local() ?: throw t
                }
            first = false
            lastConfig = conf
            lastSource = conf.source
            source = conf.source
            var force = Prefs.forceMode(this)
            appendLog("tick source=${conf.source.name.lowercase()} force=${force.ifBlank { "auto" }}")
            val mode = machine.tick(conf, force)
            status = mode
            // Stuck "Звонок" + VK 9005 used to keep HU offline. Fall back sticks as Direct.
            if (force == "wlp" && mode == Mode.DIRECT) {
                Prefs.setForceMode(this, "")
                force = ""
                appendLog("force wlp failed → Direct, сброс принуждения")
            }
            if (mode == Mode.OFFLINE) {
                val tunErr = DirectVpnService.lastError()
                if (!tunErr.isNullOrBlank()) lastError = tunErr
            } else if (mode == Mode.DIRECT || mode == Mode.WLP) {
                lastError = ""
            }
            detail = StatusCopy.of(mode, conf.source, force, lastError).reason
            appendLog("mode=${mode.name.lowercase()} ${detail}")
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(mode))
            val waitMs = if (mode == Mode.WLP) 15_000L else 30_000L
            delay(waitMs)
        }
    }

    private fun configStore(): ConfigStore {
        val cache = File(filesDir, "config-cache")
        val assets = AssetReader { name ->
            try {
                assets.open(name).bufferedReader().use { it.readText() }
            } catch (_: Exception) {
                null
            }
        }
        return ConfigStore(HttpHubClient(VpnPreferUrlOpener(this)), cache, assets, Prefs.slug(this))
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
            .setContentText(
                "mode=${mode.name.lowercase()} source=${source.name.lowercase()} force=${Prefs.forceMode(this).ifBlank { "auto" }}",
            )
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

        @Volatile
        var lastError: String = ""

        private val logLock = Any()
        private val logBuf = ArrayDeque<String>()

        fun logSnapshot(): List<String> = synchronized(logLock) { logBuf.toList() }

        fun appendLog(line: String) {
            val stamped = "${System.currentTimeMillis() % 100000}: $line"
            synchronized(logLock) {
                logBuf.addLast(stamped)
                while (logBuf.size > 400) logBuf.removeFirst()
            }
            android.util.Log.i("WlpOrch", line)
        }

        fun start(context: Context) {
            if (!Prefs.wlpEnabled(context)) {
                appendLog("start skipped: wlp_enabled=false")
                return
            }
            val intent = Intent(context, OrchestratorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun send(context: Context, action: String) {
            if (action != ACTION_STOP && !Prefs.wlpEnabled(context)) {
                appendLog("send skipped: wlp_enabled=false action=$action")
                return
            }
            val intent = Intent(context, OrchestratorService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

