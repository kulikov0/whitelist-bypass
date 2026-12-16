package wlp.car.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WanMayStartVpnTest {
    private fun cell() =
        WanCandidate("seth_lte8", 1, WanTransport.CELLULAR, hasInternet = true, validated = true, notVpn = true)

    private fun wifi() =
        WanCandidate("wlan0", 2, WanTransport.WIFI, hasInternet = true, validated = true, notVpn = true)

    @Test
    fun noWanBlocks() {
        assertFalse(WanNetworks.mayStartVpn(wan = null, softApUp = false))
        assertFalse(WanNetworks.mayStartVpn(wan = null, softApUp = true))
    }

    @Test
    fun withoutSoftApAnyWanOk() {
        assertTrue(WanNetworks.mayStartVpn(wan = cell(), softApUp = false))
        assertTrue(WanNetworks.mayStartVpn(wan = wifi(), softApUp = false))
    }

    @Test
    fun softApRequiresCellOrEth() {
        assertTrue(WanNetworks.mayStartVpn(wan = cell(), softApUp = true))
        assertFalse(WanNetworks.mayStartVpn(wan = wifi(), softApUp = true))
    }
}
