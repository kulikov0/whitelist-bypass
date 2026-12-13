package wlp.car.orch

import wlp.car.config.ProxyEndpoint

interface DirectPort {
    suspend fun start(conf: String): Boolean
    suspend fun stop()
}

interface WlpPort {
    suspend fun start(routes: String): Boolean
    suspend fun stop()
}

interface ProbePort {
    suspend fun anyReachable(endpoints: List<ProxyEndpoint>): Boolean
}
