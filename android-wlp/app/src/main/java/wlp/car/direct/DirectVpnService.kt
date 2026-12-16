package wlp.car.direct

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import go.Seq
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import wlp.car.MainActivity
import wlp.car.R
import wlp.car.net.TetherVpnShare
import wlp.car.net.WanNetworks
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.Notification as LibboxNotification

class DirectVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    private var commandServer: CommandServer? = null
    private var tunPfd: ParcelFileDescriptor? = null
    private var pendingJson: String? = null
    private var sessionId: Int = 0

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification("starting"))
        val cmdSession = intent?.getIntExtra(EXTRA_SESSION, -1) ?: -1
        when (intent?.action) {
            ACTION_STOP -> {
                // Stale STOP after a newer START must not tear down the live tunnel.
                if (cmdSession >= 0 && cmdSession < activeSession.get()) {
                    Log.i(TAG, "ignore stale STOP session=$cmdSession active=${activeSession.get()}")
                    return START_STICKY
                }
                stopEngine()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                sessionId = cmdSession
                pendingJson = intent.getStringExtra(EXTRA_CONFIG_JSON)
                try {
                    startEngine(pendingJson ?: error("missing config json"))
                    if (sessionId != activeSession.get()) {
                        Log.i(TAG, "start superseded session=$sessionId active=${activeSession.get()}")
                        stopEngine()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    markStarted(true, null)
                    Log.i(TAG, "tun up session=$sessionId")
                    TetherVpnShare.apply(this)
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(NOTIFICATION_ID, buildNotification("direct"))
                } catch (t: Throwable) {
                    Log.e(TAG, "startEngine failed", t)
                    markStarted(false, t.message ?: t.javaClass.simpleName)
                    stopEngine()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopEngine()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onRevoke() {
        stopEngine()
        stopSelf()
    }

    private fun startEngine(json: String) {
        instance = this
        ensureLibboxSetup(this)
        Libbox.checkConfig(json)

        val server = Libbox.newCommandServer(this, this)
        commandServer = server
        server.start()

        val overrides = OverrideOptions().apply { autoRedirect = false }
        server.startOrReloadService(json, overrides)
    }

    private fun stopEngine() {
        runCatching { commandServer?.closeService() }
        runCatching { commandServer?.close() }
        commandServer = null
        runCatching { tunPfd?.close() }
        tunPfd = null
        TetherVpnShare.clear()
        DefaultNetworkMonitor.onWanChanged = null
        DefaultNetworkMonitor.setListener(connectivity(), null, this)
        if (sessionId == activeSession.get() || sessionId == 0) {
            running.set(false)
        }
    }

    private fun markStarted(ok: Boolean, error: String?) {
        lastError.set(error)
        running.set(ok)
        startLatch.get()?.countDown()
    }

    // --- CommandServerHandler ---

    override fun serviceReload() {
        val json = pendingJson ?: return
        val server = commandServer ?: return
        val overrides = OverrideOptions().apply { autoRedirect = false }
        server.startOrReloadService(json, overrides)
    }

    override fun serviceStop() {
        stopSelf()
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus().apply {
            available = false
            enabled = false
        }

    override fun setSystemProxyEnabled(isEnabled: Boolean) {}

    override fun writeDebugMessage(message: String?) {
        Log.i(TAG, message ?: "")
    }

    override fun connectSSHAgent(): Int = error("ssh agent not supported")

    override fun triggerNativeCrash() {
        error("native crash requested")
    }

    // --- PlatformInterface ---

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) error("android: missing vpn permission")

        val builder =
            Builder()
                .setSession("WLP")
                .setMtu(options.mtu)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4Address = options.inet4Address
        while (inet4Address.hasNext()) {
            val address = inet4Address.next()
            builder.addAddress(address.address(), address.prefix())
        }
        val inet6Address = options.inet6Address
        while (inet6Address.hasNext()) {
            val address = inet6Address.next()
            builder.addAddress(address.address(), address.prefix())
        }

        if (options.autoRoute) {
            val dnsMode = options.dnsMode?.value
            if (dnsMode != null && dnsMode != Libbox.DNSModeDisabled) {
                val dnsServerAddress = options.dnsServerAddress
                while (dnsServerAddress.hasNext()) {
                    builder.addDnsServer(dnsServerAddress.next())
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val inet4RouteAddress = options.inet4RouteAddress
                if (inet4RouteAddress.hasNext()) {
                    while (inet4RouteAddress.hasNext()) {
                        val prefix = inet4RouteAddress.next()
                        builder.addRoute(prefix.address(), prefix.prefix())
                    }
                } else {
                    builder.addRoute("0.0.0.0", 0)
                }
                val inet6RouteAddress = options.inet6RouteAddress
                if (inet6RouteAddress.hasNext()) {
                    while (inet6RouteAddress.hasNext()) {
                        val prefix = inet6RouteAddress.next()
                        builder.addRoute(prefix.address(), prefix.prefix())
                    }
                }
                val inet4Exclude = options.inet4RouteExcludeAddress
                while (inet4Exclude.hasNext()) {
                    val prefix = inet4Exclude.next()
                    builder.excludeRoute(
                        android.net.IpPrefix(
                            java.net.InetAddress.getByName(prefix.address()),
                            prefix.prefix(),
                        ),
                    )
                }
                val inet6Exclude = options.inet6RouteExcludeAddress
                while (inet6Exclude.hasNext()) {
                    val prefix = inet6Exclude.next()
                    builder.excludeRoute(
                        android.net.IpPrefix(
                            java.net.InetAddress.getByName(prefix.address()),
                            prefix.prefix(),
                        ),
                    )
                }
            } else {
                val inet4RouteRange = options.inet4RouteRange
                if (inet4RouteRange.hasNext()) {
                    while (inet4RouteRange.hasNext()) {
                        val address = inet4RouteRange.next()
                        builder.addRoute(address.address(), address.prefix())
                    }
                } else {
                    builder.addRoute("0.0.0.0", 0)
                }
                val inet6RouteRange = options.inet6RouteRange
                while (inet6RouteRange.hasNext()) {
                    val address = inet6RouteRange.next()
                    builder.addRoute(address.address(), address.prefix())
                }
            }

            val includePackage = options.includePackage
            while (includePackage.hasNext()) {
                try {
                    builder.addAllowedApplication(includePackage.next())
                } catch (_: NameNotFoundException) {
                }
            }
            val excludePackage = options.excludePackage
            while (excludePackage.hasNext()) {
                try {
                    builder.addDisallowedApplication(excludePackage.next())
                } catch (_: NameNotFoundException) {
                }
            }
        }

        // Do NOT addDisallowedApplication(packageName): hub fetch must enter tun so
        // ruserverhub.ru can ride PROXY. Binding to the VPN Network while disallowed
        // yields EPERM on this HU.

        val wan = WanNetworks.pick(connectivity())?.first
        if (wan != null && Build.VERSION.SDK_INT >= 22) {
            builder.setUnderlyingNetworks(arrayOf(wan))
        }

        runCatching { tunPfd?.close() }
        tunPfd = null
        val pfd = builder.establish() ?: error("android: vpn establish failed")
        tunPfd = pfd
        pinUnderlying(wan)
        return pfd.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("android: connection owner not found")
        }
        val uid =
            connectivity().getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort),
            )
        if (uid == Process.INVALID_UID) error("android: connection owner not found")
        return ConnectionOwner().apply {
            userId = uid
            userName = ""
            setAndroidPackageNames(StringArray(emptyList<String>().iterator()))
        }
    }

    private fun pinUnderlying(wan: android.net.Network?) {
        if (Build.VERSION.SDK_INT < 22 || wan == null) return
        runCatching { setUnderlyingNetworks(arrayOf(wan)) }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.onWanChanged = { network -> pinUnderlying(network) }
        DefaultNetworkMonitor.setListener(connectivity(), listener, this)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        DefaultNetworkMonitor.onWanChanged = null
        DefaultNetworkMonitor.setListener(connectivity(), null, this)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val connectivity = connectivity()
        val networks = connectivity.allNetworks
        val systemIfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val out = mutableListOf<LibboxNetworkInterface>()

        for (network in networks) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            val link = connectivity.getLinkProperties(network) ?: continue
            val name = link.interfaceName ?: continue
            if (wlp.car.net.WanNetwork.isTetherIface(name)) continue
            if (link.linkAddresses.any {
                    wlp.car.net.WanNetwork.isSoftApAddress(it.address.hostAddress)
                }
            ) {
                continue
            }
            val nif = systemIfaces.find { it.name == name } ?: continue

            val box = LibboxNetworkInterface()
            box.name = name
            box.index = nif.index
            runCatching { box.mtu = nif.mtu }
            box.type =
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
            box.dnsServer =
                StringArray(link.dnsServers.mapNotNull { it.hostAddress }.iterator())
            box.gateway =
                StringArray(
                    link.routes
                        .filter { it.destination.prefixLength == 0 }
                        .mapNotNull { it.gateway?.hostAddress }
                        .iterator(),
                )
            box.addresses =
                StringArray(
                    nif.interfaceAddresses.map { addr ->
                        val host =
                            if (addr.address is Inet6Address) {
                                Inet6Address.getByAddress(addr.address.address).hostAddress
                            } else {
                                addr.address.hostAddress
                            }
                        "$host/${addr.networkPrefixLength}"
                    }.iterator(),
                )
            var flags = 0
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (nif.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (nif.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (nif.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            box.flags = flags
            box.metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            out += box
        }
        return InterfaceArray(out.iterator())
    }

    override fun underNetworkExtension(): Boolean = false

    override fun underAppStore(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() {}

    override fun readWIFIState(): WIFIState? = null

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        error("platform shell disabled")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession = error("platform shell disabled")

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession =
        error("platform bridge disabled")

    override fun lookupUser(username: String?): PlatformUser =
        error("lookupUser not supported")

    override fun lookupSFTPServer(): String = error("sftp not supported")

    override fun readSystemSSHHostKey(): String = error("ssh host key not supported")

    override fun tailscaleHostname(): String = "${Build.MANUFACTURER} ${Build.MODEL}"

    override fun registerMyInterface(name: String?) {}

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

    override fun sendNotification(notification: LibboxNotification?) {}

    override fun cancelNotification(identifier: String?, typeID: Int) {}

    private fun connectivity(): ConnectivityManager =
        getSystemService(ConnectivityManager::class.java)

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "WLP Direct", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_power)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .build()

    companion object {
        private const val TAG = "DirectVpnService"
        const val CHANNEL_ID = "wlp_direct"
        const val NOTIFICATION_ID = 43
        const val ACTION_START = "wlp.car.DIRECT_START"
        const val ACTION_STOP = "wlp.car.DIRECT_STOP"
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_SESSION = "session"

        @Volatile
        private var instance: DirectVpnService? = null

        private val setupDone = AtomicBoolean(false)
        private val running = AtomicBoolean(false)
        private val lastError = AtomicReference<String?>(null)
        private val startLatch = AtomicReference<CountDownLatch?>(null)
        private val activeSession = java.util.concurrent.atomic.AtomicInteger(0)
        private val gate = Any()

        fun ensureLibboxSetup(context: Context) {
            if (!setupDone.compareAndSet(false, true)) return
            Seq.setContext(context.applicationContext)
            val files = context.filesDir
            val cache = context.cacheDir
            val options =
                SetupOptions().apply {
                    basePath = files.absolutePath
                    workingPath = files.absolutePath
                    tempPath = cache.absolutePath
                    fixAndroidStack = true
                    logMaxLines = 300
                }
            Libbox.setup(options)
        }

        fun isRunning(): Boolean = running.get()

        fun lastError(): String? = lastError.get()

        fun requestStart(
            context: Context,
            json: String,
            timeoutMs: Long = 20_000L,
        ): Boolean {
            val session: Int
            val latch = CountDownLatch(1)
            synchronized(gate) {
                // Tear down previous tunnel in-process. Do not enqueue STOP:
                // a queued STOP after START was killing tun0 on this HU.
                instance?.let {
                    Log.i(TAG, "requestStart: sync-stop previous")
                    it.stopEngine()
                    it.stopSelf()
                    instance = null
                }
                lastError.set(null)
                running.set(false)
                session = activeSession.incrementAndGet()
                startLatch.set(latch)
            }

            val intent =
                Intent(context, DirectVpnService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CONFIG_JSON, json)
                    .putExtra(EXTRA_SESSION, session)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }

            val ok = latch.await(timeoutMs, TimeUnit.MILLISECONDS) && running.get()
            if (!ok && lastError.get() == null) {
                lastError.set("timeout waiting for libbox start")
            }
            Log.i(TAG, "requestStart session=$session ok=$ok err=${lastError.get()}")
            return ok
        }

        fun requestStop(context: Context) {
            synchronized(gate) {
                activeSession.incrementAndGet()
                instance?.let {
                    it.stopEngine()
                    it.stopSelf()
                    instance = null
                }
                running.set(false)
            }
            // Intent only if nothing was attached; avoid STOP/START races on restart.
            if (instance == null && !running.get()) {
                // already stopped in-process
            }
        }
    }
}
