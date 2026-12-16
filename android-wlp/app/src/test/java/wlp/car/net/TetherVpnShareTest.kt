package wlp.car.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TetherVpnShareTest {
    @Test
    fun decide_clearsWhenShareOff() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = false, tunUp = true, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun decide_clearsWhenTunDown() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = true, tunUp = false, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun decide_clearsWhenNoAp() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = true, tunUp = true, apIfaces = emptyList()),
        )
    }

    @Test
    fun decide_appliesWhenShareTunAndAp() {
        assertEquals(
            TetherVpnShare.Decision.Apply,
            TetherVpnShare.decide(share = true, tunUp = true, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun decide_clearsWhenTunnelUnstable() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(
                share = true,
                tunUp = true,
                apIfaces = listOf("wlan0"),
                tunnelStable = false,
            ),
        )
    }

    @Test
    fun script_masqueradesTunAndDropsWan() {
        val script = TetherVpnShare.buildShareScript(listOf("wlan0"), listOf("seth_lte8"))
        assertTrue(script.contains("iptables -t nat -A WLP_SHARE_NAT -o tun0 -j MASQUERADE"))
        assertTrue(script.contains("-i wlan0 -o tun0 -j ACCEPT"))
        assertTrue(script.contains("-i wlan0 -o seth_lte8 -j DROP"))
        assertFalse(script.contains("WLP_SHARE_NAT -o seth_lte8"))
    }
}
