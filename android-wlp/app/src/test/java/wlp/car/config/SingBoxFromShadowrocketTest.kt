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

    @Test
    fun hubAlwaysGoesThroughProxyAndFinalIsNotMatchAllRule() {
        val sample = javaClass.getResource("/fixtures/sample.conf")!!.readText()
        val json = SingBoxFromShadowrocket.toSingBoxJson(sample)
        assertTrue(json.contains("ruserverhub.ru"))
        // FINAL must not become a bare catch-all rule; it sets route.final only.
        assertTrue(!json.contains("{\"outbound\": \"direct\"}"))
        assertTrue(!json.contains("{\"outbound\": \"proxy\"}"))
        assertTrue(json.contains("\"final\": \"proxy\"") || json.contains("\"final\":\"proxy\""))
    }

    @Test
    fun shadowrocketFinalDirectBecomesRouteFinal() {
        val conf = """
            [Proxy]
            NodeA = vless,1.2.3.4,443,password=x,encryption=none,tls=true
            [Rule]
            DOMAIN-SUFFIX,blocked.test,PROXY
            FINAL,DIRECT
        """.trimIndent()
        val json = SingBoxFromShadowrocket.toSingBoxJson(conf)
        assertTrue(json.contains("\"final\": \"direct\"") || json.contains("\"final\":\"direct\""))
        assertTrue(json.contains("ruserverhub.ru"))
        assertTrue(json.contains("blocked.test"))
    }
}
