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

    suspend fun tick(conf: ResolvedConfig): Mode {
        val endpoints = ShadowrocketConf.parse(conf.clientConf).primaryEndpoints()

        when (mode) {
            Mode.DIRECT -> {
                if (probe.anyReachable(endpoints)) {
                    return mode
                }
                direct.stop()
                mode = Mode.CONNECTING
                if (wlp.start(conf.proxyRoutes)) {
                    mode = Mode.WLP
                } else {
                    mode = Mode.OFFLINE
                }
            }
            Mode.WLP -> {
                if (probe.anyReachable(endpoints)) {
                    wlp.stop()
                    mode = Mode.CONNECTING
                    if (direct.start(conf.clientConf)) {
                        mode = Mode.DIRECT
                    } else {
                        direct.stop()
                        if (wlp.start(conf.proxyRoutes)) {
                            mode = Mode.WLP
                        } else {
                            mode = Mode.OFFLINE
                        }
                    }
                }
            }
            Mode.OFFLINE, Mode.CONNECTING -> {
                mode = Mode.CONNECTING
                if (direct.start(conf.clientConf)) {
                    mode = Mode.DIRECT
                } else {
                    direct.stop()
                    if (wlp.start(conf.proxyRoutes)) {
                        mode = Mode.WLP
                    } else {
                        mode = Mode.OFFLINE
                    }
                }
            }
        }
        return mode
    }
}
