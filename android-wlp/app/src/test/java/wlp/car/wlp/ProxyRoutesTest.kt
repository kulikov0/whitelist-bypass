package wlp.car.wlp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRoutesTest {
    @Test
    fun parseSkipsCallAndDirect() {
        val text =
            """
            # comment
            DOMAIN-SUFFIX,telegram.org,PROXY
            DOMAIN-SUFFIX,vk.ru,PROXY
            DOMAIN-SUFFIX,okcdn.ru
            DOMAIN,api.statsig.com,PROXY
            DOMAIN-KEYWORD,instagram,PROXY
            IP-CIDR,91.108.4.0/22,PROXY,no-resolve
            IP-CIDR,10.0.0.0/8,DIRECT
            IP-CIDR,0.0.0.0/0,PROXY
            PROCESS-NAME,Telegram,PROXY
            socks://user:pass@127.0.0.1:1081
            FINAL,DIRECT
            """.trimIndent()
        val routes = ParsedProxyRoutes.parse(text)
        val domains = routes.matchDomains().joinToString("\n")
        assertFalse(domains.contains("vk.ru"))
        assertFalse(domains.contains("okcdn.ru"))
        assertTrue(domains.contains("telegram.org"))
        assertTrue(domains.contains("api.statsig.com"))
        assertFalse(domains.contains("instagram"))
        val cidrs = routes.ipv4Cidrs().joinToString("\n")
        assertTrue(cidrs.contains("198.18.0.0/15"))
        assertTrue(cidrs.contains("91.108.4.0/22"))
        assertFalse(cidrs.contains("10.0.0.0/8"))
        assertFalse(cidrs.contains("0.0.0.0/0"))
        assertTrue(routes.matches("a.telegram.org"))
        assertTrue(routes.matches("cdninstagram.com"))
        assertFalse(routes.matches("vk.ru"))
        assertFalse(routes.matches("calls.okcdn.ru"))
        assertFalse(routes.matches("ya.ru"))
    }
}
