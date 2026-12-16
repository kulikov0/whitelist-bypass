package wlp.car.config

import org.junit.Assert.assertEquals
import org.junit.Test

class ShadowrocketConfTest {
    @Test
    fun parsesHostsAndPrimaryGroup() {
        val text = javaClass.getResource("/fixtures/sample.conf")!!.readText()
        val parsed = ShadowrocketConf.parse(text)
        assertEquals(2, parsed.proxies.size)
        assertEquals("1.2.3.4", parsed.proxies[0].host)
        assertEquals(443, parsed.proxies[0].port)
        assertEquals(listOf("NodeA", "NodeB"), parsed.primaryEndpoints().map { it.name })
    }
}
