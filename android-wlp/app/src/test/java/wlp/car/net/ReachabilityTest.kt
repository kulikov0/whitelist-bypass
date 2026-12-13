package wlp.car.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wlp.car.config.ProxyEndpoint

class ReachabilityTest {
    @Test
    fun anyHostOk() = runBlocking {
        val r = Reachability(connector = Connector { host, _, _ -> host == "1.2.3.4" })
        assertTrue(r.anyReachable(listOf(ProxyEndpoint("A", "vless", "1.2.3.4", 443))))
    }

    @Test
    fun noneReachable() = runBlocking {
        val r = Reachability(connector = Connector { _, _, _ -> false })
        assertFalse(r.anyReachable(listOf(ProxyEndpoint("A", "vless", "1.2.3.4", 443))))
    }
}
