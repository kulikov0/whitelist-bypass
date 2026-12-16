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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import wlp.car.MainActivity
import wlp.car.R
import wlp.car.config.AssetReader
import wlp.car.config.ConfigSource
import wlp.car.config.ConfigStore
import wlp.car.config.ResolvedConfig
import wlp.car.direct.DefaultNetworkMonitor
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
    private val wanGate = WanGateWatchdog()
    private val wanWake = Channel<Unit>(Channel.CONFLATED)
    private var previousWanChanged: ((android.net.Network?) -> Unit)? = null
    private var ownsWanWake = false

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
        installWanWake()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                loopJob?.cancel()
                clearWanWake()
                activity = RuntimeActivity.OFF
                facts =
                    facts.copy(
                        activity = RuntimeActivity.OFF,
                        activityLabel = RuntimeLabels.activity(RuntimeActivity.OFF),
                        tunLabel = "down",
                        shareLabel = "выкл",
                    )
                status = Mode.OFFLINE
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
        clearWanWake()
        runCatching {
            kotlinx.coroutines.runBlocking {
                shutdownEngines()
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun installWanWake() {
        if (ownsWanWake) return
        previousWanChanged = DefaultNetworkMonitor.onWanChanged
        DefaultNetworkMonitor.onWanChanged = { net ->
            previousWanChanged?.invoke(net)
            wanWake.trySend(Unit)
        }
        ownsWanWake = true
    }

    private fun clearWanWake() {
        if (!ownsWanWake) return
        DefaultNetworkMonitor.onWanChanged = previousWanChanged
        previousWanChanged = null
        ownsWanWake = false
    }

    private suspend fun waitGate(ms: Long) {
        withTimeoutOrNull(ms) { wanWake.receive() }
    }

    private suspend fun shutdownEngines() {
        runCatching { wlpPort.stop() }
        runCatching { directPort.stop() }
        runCatching { TetherVpnShare.clear() }
    }

    private fun enginesUp(): Boolean =
        runCatching { directPort.isUp() }.getOrDefault(false) || DirectVpnService.isRunning()

    private suspend fun runLoop() {
        val store = configStore()
        var first = true
        var wasWaitingGate = false
        while (scope.isActive) {
            if (!Prefs.wlpEnabled(this)) {
                publishFacts(
                    enabled = false,
                    waitingWan = false,
                    mode = Mode.OFFLINE,
                    wanName = null,
                    softAp = WanNetworks.softApUp(),
                )
                runCatching { TetherVpnShare.clear() }
                waitGate(5_000L)
                continue
            }
            val cm = getSystemService(ConnectivityManager::class.java)
            val wanPair = WanNetworks.pick(cm)
            val softAp = WanNetworks.softApUp()
            val mayStart = WanNetworks.mayStartVpn(wanPair?.second, softApUp = softAp)
            if (!mayStart) {
                status = Mode.OFFLINE
                detail =
                    if (softAp) {
                        "Точка доступа без LTE/Ethernet — жду WAN"
                    } else {
                        "Нет сети для обхода"
                    }
                lastError = ""
                publishFacts(
                    enabled = true,
                    waitingWan = true,
                    mode = Mode.OFFLINE,
                    wanName = wanPair?.second?.name,
                    softAp = softAp,
                )
                val up = enginesUp()
                when (wanGate.decide(mayStartVpn = false, enginesUp = up)) {
                    WanGateAction.TeardownAndWait -> {
                        appendLog(
                            "wan gate: teardown softap=$softAp wan=${wanPair?.second?.name ?: "none"}",
                        )
                        runCatching { shutdownEngines() }
                        runCatching { TetherVpnShare.clear() }
                    }
                    WanGateAction.WaitOnly -> {
                        appendLog(
                            "wan gate: wait softap=$softAp wan=${wanPair?.second?.name ?: "none"}",
                        )
                        runCatching { TetherVpnShare.apply(this, tunnelStable = false) }
                    }
                    WanGateAction.Tick -> {
                        // unreachable while mayStart=false
                    }
                }
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification(Mode.OFFLINE))
                wasWaitingGate = true
                waitGate(wanGate.nextBackoffMs())
                continue
            }
            if (wasWaitingGate) {
                wanGate.onGateOpen()
                wasWaitingGate = false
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
            // WLP goes through LibboxGateway, not DirectVpnEngine.isUp().
            val tunnelStable =
                (mode == Mode.DIRECT || mode == Mode.WLP) && DirectVpnService.isRunning()
            if (tunnelStable) {
                wanGate.onSuccessfulTunnel()
            }
            runCatching { TetherVpnShare.apply(this, tunnelStable = tunnelStable) }
            publishFacts(
                enabled = true,
                waitingWan = false,
                mode = mode,
                wanName = wanPair?.second?.name,
                softAp = softAp,
                tunnelStable = tunnelStable,
            )
            appendLog(
                "mode=${mode.name.lowercase()} activity=${activity.name.lowercase()} ${detail}",
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(mode))
            val waitMs = if (mode == Mode.WLP) 15_000L else 30_000L
            waitGate(waitMs)
        }
    }

    private fun publishFacts(
        enabled: Boolean,
        waitingWan: Boolean,
        mode: Mode,
        wanName: String?,
        softAp: Boolean,
        tunnelStable: Boolean = false,
    ) {
        val act = RuntimeLabels.fromMode(enabled, waitingWan, mode, lastError)
        activity = act
        val shareWant = Prefs.shareVpnToHotspot(this)
        facts =
            RuntimeFacts(
                activity = act,
                activityLabel = RuntimeLabels.activity(act),
                wanLabel = wanName ?: "нет",
                softApLabel = if (softAp) "вкл" else "выкл",
                tunLabel = if (tunnelStable) "up" else "down",
                shareLabel =
                    when {
                        !shareWant -> "выкл"
                        tunnelStable && softAp -> "через туннель"
                        shareWant && !tunnelStable -> "ждёт туннель"
                        else -> "вкл, без SoftAP"
                    },
            )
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
                "mode=${mode.name.lowercase()} activity=${activity.name.lowercase()} " +
                    "source=${source.name.lowercase()} force=${Prefs.forceMode(this).ifBlank { "auto" }} " +
                    "enabled=${Prefs.wlpEnabled(this)}",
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

        @Volatile
        var activity: RuntimeActivity = RuntimeActivity.OFF

        @Volatile
        var facts: RuntimeFacts =
            RuntimeFacts(
                activity = RuntimeActivity.OFF,
                activityLabel = RuntimeLabels.activity(RuntimeActivity.OFF),
                wanLabel = "—",
                softApLabel = "—",
                tunLabel = "—",
                shareLabel = "—",
            )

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

