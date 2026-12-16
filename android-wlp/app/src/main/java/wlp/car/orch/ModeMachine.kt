package wlp.car.orch

import wlp.car.config.ResolvedConfig
import wlp.car.config.ShadowrocketConf

class ModeMachine(
    private val direct: DirectPort,
    private val wlp: WlpPort,
    private val probe: ProbePort,
) {
    var mode: Mode = Mode.OFFLINE
        private set

    fun reset() {
        mode = Mode.OFFLINE
    }

    suspend fun tick(conf: ResolvedConfig, force: String = ""): Mode {
        when (force) {
            // VK 9005 / hub down: fall back to Direct (caller may clear force).
            "wlp" -> return ensureWlp(conf, fallbackDirect = true)
            "direct" -> return ensureDirect(conf)
        }

        val endpoints = ShadowrocketConf.parse(conf.clientConf).primaryEndpoints()

        when (mode) {
            Mode.DIRECT -> {
                if (!direct.isUp()) {
                    return ensureDirect(conf, fallbackWlp = true)
                }
                if (probe.anyReachable(endpoints)) {
                    return mode
                }
                // Hotspot / WAN flap: keep Direct while tun is up.
                return mode
            }
            Mode.WLP -> {
                if (probe.anyReachable(endpoints)) {
                    return ensureDirect(conf, fallbackWlp = true)
                }
            }
            Mode.OFFLINE, Mode.CONNECTING -> {
                return ensureDirect(conf, fallbackWlp = true)
            }
        }
        return mode
    }

    private suspend fun ensureWlp(conf: ResolvedConfig, fallbackDirect: Boolean = false): Mode {
        if (mode == Mode.WLP) return mode
        if (mode == Mode.DIRECT) {
            direct.stop()
        }
        mode = Mode.CONNECTING
        if (wlp.start(conf.proxyRoutes)) {
            mode = Mode.WLP
            return mode
        }
        if (fallbackDirect && direct.start(conf.clientConf)) {
            mode = Mode.DIRECT
            return mode
        }
        if (fallbackDirect) {
            direct.stop()
        }
        mode = Mode.OFFLINE
        return mode
    }

    private suspend fun ensureDirect(conf: ResolvedConfig, fallbackWlp: Boolean = false): Mode {
        if (mode == Mode.DIRECT && direct.isUp()) return mode
        if (mode == Mode.WLP) {
            wlp.stop()
        }
        mode = Mode.CONNECTING
        if (direct.start(conf.clientConf)) {
            mode = Mode.DIRECT
            return mode
        }
        direct.stop()
        if (fallbackWlp && wlp.start(conf.proxyRoutes)) {
            mode = Mode.WLP
        } else {
            mode = Mode.OFFLINE
        }
        return mode
    }
}
