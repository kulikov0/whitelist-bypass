package wlp.car.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import wlp.car.config.ConfigSource
import wlp.car.orch.Mode

class StatusCopyTest {
    @Test
    fun directHub() {
        val s = StatusCopy.of(Mode.DIRECT, ConfigSource.HUB, "", "")
        assertEquals("Direct", s.headline)
        assertEquals("Конфиг с хаба", s.reason)
        assertEquals("хаб", s.configLabel)
        assertEquals("авто", s.forceLabel)
        assertEquals("ошибок нет", s.errorLabel)
        assertEquals(StatusDot.GREEN, s.dot)
    }

    @Test
    fun bundleOnWhitelist() {
        val s = StatusCopy.of(Mode.DIRECT, ConfigSource.BUNDLE, "", "")
        assertEquals("Конфиг из приложения, хаб недоступен", s.reason)
        assertEquals("приложение", s.configLabel)
    }

    @Test
    fun forceWlpAndVkAuth() {
        val s = StatusCopy.of(Mode.OFFLINE, ConfigSource.BUNDLE, "wlp", "VK API error 9005")
        assertEquals("Нет сети", s.headline)
        assertEquals("Звонок ВК: нужна авторизация", s.reason)
        assertEquals(StatusDot.RED, s.dot)
        assertEquals("звонок", s.forceLabel)
    }

    @Test
    fun vpnPermission() {
        val s = StatusCopy.of(Mode.OFFLINE, ConfigSource.BUNDLE, "", "vpn_permission_needed")
        assertEquals("Нужно разрешение VPN", s.reason)
    }
}
