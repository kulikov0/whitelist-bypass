package wlp.car.direct

import wlp.car.config.SingBoxFromShadowrocket
import wlp.car.orch.DirectPort

class DirectVpnEngine(
    private val gateway: LibboxGateway,
) : DirectPort {
    @Volatile
    private var running = false

    override suspend fun start(conf: String): Boolean {
        stop()
        val json = try {
            SingBoxFromShadowrocket.toSingBoxJson(conf)
        } catch (_: Exception) {
            return false
        }
        val ok = gateway.start(json)
        running = ok
        return ok
    }

    override suspend fun stop() {
        if (!running) {
            gateway.stop()
            return
        }
        gateway.stop()
        running = false
    }

    override fun isUp(): Boolean = running && DirectVpnService.isRunning()
}
