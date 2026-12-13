package wlp.car.direct

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectVpnEngineTest {
    private val sample = """
        [Proxy]
        NodeA = vless,1.2.3.4,443,password=uuid-test,encryption=none,tls=true
        [Proxy Group]
        PROXY = fallback, NodeA, interval=300, timeout=5
        [Rule]
        FINAL,PROXY
    """.trimIndent()

    @Test
    fun startSucceedsWhenGatewayConnects() = runBlocking {
        val gateway = FakeLibboxGateway(connectOk = true)
        val engine = DirectVpnEngine(gateway)
        assertTrue(engine.start(sample))
        assertTrue(gateway.lastJson!!.contains("\"type\": \"vless\""))
        assertTrue(gateway.started)
    }

    @Test
    fun startFailsWhenGatewayRejects() = runBlocking {
        val gateway = FakeLibboxGateway(connectOk = false)
        val engine = DirectVpnEngine(gateway)
        assertFalse(engine.start(sample))
    }

    @Test
    fun stopStopsGateway() = runBlocking {
        val gateway = FakeLibboxGateway(connectOk = true)
        val engine = DirectVpnEngine(gateway)
        engine.start(sample)
        engine.stop()
        assertTrue(gateway.stopped)
    }
}

private class FakeLibboxGateway(
    private val connectOk: Boolean,
) : LibboxGateway {
    var lastJson: String? = null
    var started = false
    var stopped = false
    override fun start(json: String): Boolean {
        lastJson = json
        started = connectOk
        return connectOk
    }

    override fun stop() {
        stopped = true
        started = false
    }
}
