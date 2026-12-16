package wlp.car.wlp

import org.junit.Assert.assertTrue
import org.junit.Test

class WlpSingBoxTest {
    @Test
    fun buildsSocksOutboundAndFakeIp() {
        val routes =
            ParsedProxyRoutes.parse(
                """
                DOMAIN-SUFFIX,telegram.org,PROXY
                IP-CIDR,91.108.4.0/22,PROXY
                """.trimIndent(),
            )
        val json = WlpSingBox.toSingBoxJson(routes)
        assertTrue(json.contains("\"type\": \"socks\""))
        assertTrue(json.contains("\"server\": \"127.0.0.1\""))
        assertTrue(json.contains("\"type\": \"fakeip\""))
        assertTrue(json.contains("198.18.0.0/15"))
        assertTrue(json.contains("91.108.4.0/22"))
        assertTrue(json.contains("telegram.org"))
    }
}
