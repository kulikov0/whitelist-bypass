package wlp.car.orch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import wlp.car.config.ConfigSource
import wlp.car.config.ProxyEndpoint
import wlp.car.config.ResolvedConfig

class ModeMachineTest {
    private val sampleConf = """
        [Proxy]
        NodeA = vless,1.2.3.4,443,password=x,encryption=none,tls=true
        [Proxy Group]
        PROXY = fallback, NodeA, interval=300, timeout=5
        [Rule]
        FINAL,PROXY
    """.trimIndent()

    private fun bundleConfig() = ResolvedConfig(sampleConf, "ROUTES", ConfigSource.BUNDLE)

    @Test
    fun directSuccessStaysDirect() = runBlocking {
        val direct = FakeDirect(ok = true)
        val wlp = FakeWlp()
        val m = ModeMachine(direct, wlp, FakeProbe(true))
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        assertEquals(1, direct.starts)
        assertEquals(0, wlp.starts)
    }

    @Test
    fun directDropsToWlpWhenProbeFails() = runBlocking {
        val direct = FakeDirect(ok = true)
        val wlp = FakeWlp(ok = true)
        val probe = FakeProbe(true)
        val m = ModeMachine(direct, wlp, probe)
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        probe.reachable = false
        assertEquals(Mode.WLP, m.tick(bundleConfig()))
        assertEquals(1, wlp.starts)
    }

    @Test
    fun directFailGoesWlp() = runBlocking {
        val m = ModeMachine(FakeDirect(ok = false), FakeWlp(ok = true), FakeProbe(false))
        assertEquals(Mode.WLP, m.tick(bundleConfig()))
    }

    @Test
    fun wlpRecoversToDirectWhenProbeOk() = runBlocking {
        val direct = FakeDirect(results = mutableListOf(false, true))
        val wlp = FakeWlp(ok = true)
        val probe = FakeProbe(false)
        val m = ModeMachine(direct, wlp, probe)
        assertEquals(Mode.WLP, m.tick(bundleConfig()))
        probe.reachable = true
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        assertEquals(1, wlp.stops)
    }

    @Test
    fun forceWlpLeavesDirectEvenWhenProbeOk() = runBlocking {
        val direct = FakeDirect(ok = true)
        val wlp = FakeWlp(ok = true)
        val m = ModeMachine(direct, wlp, FakeProbe(true))
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        assertEquals(Mode.WLP, m.tick(bundleConfig(), force = "wlp"))
        assertEquals(1, wlp.starts)
        assertEquals(1, direct.stops)
        assertEquals(Mode.WLP, m.tick(bundleConfig(), force = "wlp"))
        assertEquals(1, wlp.starts)
    }

    @Test
    fun forceDirectStaysEvenWhenProbeFails() = runBlocking {
        val direct = FakeDirect(ok = true)
        val wlp = FakeWlp(ok = true)
        val probe = FakeProbe(true)
        val m = ModeMachine(direct, wlp, probe)
        assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
        probe.reachable = false
        assertEquals(Mode.DIRECT, m.tick(bundleConfig(), force = "direct"))
        assertEquals(0, wlp.starts)
    }
}

private class FakeDirect(
    private val ok: Boolean = true,
    results: MutableList<Boolean>? = null,
) : DirectPort {
    private val queue = results ?: mutableListOf(ok)
    var starts = 0
    var stops = 0
    override suspend fun start(conf: String): Boolean {
        starts += 1
        return if (queue.isEmpty()) ok else queue.removeAt(0)
    }

    override suspend fun stop() {
        stops += 1
    }
}

private class FakeWlp(private val ok: Boolean = true) : WlpPort {
    var starts = 0
    var stops = 0
    override suspend fun start(routes: String): Boolean {
        starts += 1
        return ok
    }

    override suspend fun stop() {
        stops += 1
    }
}

private class FakeProbe(var reachable: Boolean) : ProbePort {
    override suspend fun anyReachable(endpoints: List<ProxyEndpoint>): Boolean = reachable
}
