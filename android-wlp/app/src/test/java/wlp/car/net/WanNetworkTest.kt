package wlp.car.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WanNetworkTest {
    @Test
    fun hotspotMustNotBeatCellular() {
        val cell = cand("ccmni0", WanTransport.CELLULAR)
        val ap = cand("ap0", WanTransport.WIFI)
        val wlan1 = cand("wlan1", WanTransport.WIFI, validated = true)
        val picked = WanNetwork.pick(listOf(ap, wlan1, cell))
        assertEquals("ccmni0", picked?.name)
    }

    @Test
    fun onlyHotspotYieldsNothing() {
        assertNull(WanNetwork.pick(listOf(cand("ap0", WanTransport.WIFI, validated = true))))
        assertNull(WanNetwork.pick(listOf(cand("wlan1", WanTransport.WIFI, hasInternet = true))))
    }

    @Test
    fun wifiStaOkWhenNoCell() {
        val sta = cand("wlan0", WanTransport.WIFI, validated = true)
        assertEquals("wlan0", WanNetwork.pick(listOf(sta, cand("ap0", WanTransport.WIFI)))?.name)
    }

    @Test
    fun skipVpnAndLoopTetherNames() {
        assertTrue(WanNetwork.isTetherIface("rndis0"))
        assertTrue(WanNetwork.isTetherIface("swlan0"))
        val vpn = cand("tun0", WanTransport.OTHER, notVpn = false)
        val eth = cand("eth0", WanTransport.ETHERNET)
        assertEquals("eth0", WanNetwork.pick(listOf(vpn, eth))?.name)
    }

    @Test
    fun softApHostAddresses() {
        assertTrue(WanNetwork.isSoftApAddress("192.168.43.1"))
        assertTrue(WanNetwork.isSoftApAddress("192.168.42.1"))
        assertTrue(!WanNetwork.isSoftApAddress("10.0.2.15"))
        assertTrue(!WanNetwork.isSoftApAddress("192.168.1.10"))
    }

    @Test
    fun unisocCellPreferredOverWifiName() {
        val cell = cand("seth_lte8", WanTransport.CELLULAR)
        val wifi = cand("wlan0", WanTransport.WIFI, validated = true)
        assertEquals("seth_lte8", WanNetwork.pick(listOf(wifi, cell))?.name)
    }

    @Test
    fun cellularBeatsWifiEvenIfCellNotValidated() {
        val wifi = cand("wlan0", WanTransport.WIFI, validated = true)
        val cell = cand("seth_lte8", WanTransport.CELLULAR, validated = false, hasInternet = true)
        assertEquals("seth_lte8", WanNetwork.pick(listOf(wifi, cell))?.name)
    }

    private fun cand(
        name: String,
        transport: WanTransport,
        hasInternet: Boolean = true,
        validated: Boolean = true,
        notVpn: Boolean = true,
    ) = WanCandidate(name, 1, transport, hasInternet, validated, notVpn)
}
