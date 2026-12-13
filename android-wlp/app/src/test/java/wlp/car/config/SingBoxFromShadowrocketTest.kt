package wlp.car.config

import org.junit.Assert.assertTrue
import org.junit.Test

class SingBoxFromShadowrocketTest {
    @Test
    fun buildsOutboundForVless() {
        val sample = javaClass.getResource("/fixtures/sample.conf")!!.readText()
        val json = SingBoxFromShadowrocket.toSingBoxJson(sample)
        assertTrue(json.contains("\"type\": \"vless\""))
        assertTrue(json.contains("1.2.3.4"))
        assertTrue(json.contains("\"type\": \"hysteria2\"") || json.contains("\"type\":\"hysteria2\""))
        assertTrue(json.contains("5.6.7.8"))
    }

    @Test
    fun includesSelectorAndFinalRoute() {
        val sample = javaClass.getResource("/fixtures/sample.conf")!!.readText()
        val json = SingBoxFromShadowrocket.toSingBoxJson(sample)
        assertTrue(json.contains("\"tag\": \"proxy\""))
        assertTrue(json.contains("tun-in") || json.contains("\"type\": \"tun\""))
    }
}
