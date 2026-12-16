package wlp.car.orch

import org.junit.Assert.assertEquals
import org.junit.Test

class WanGateWatchdogTest {
    @Test
    fun closedGateWithEnginesUp_teardown() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.TeardownAndWait,
            w.decide(mayStartVpn = false, enginesUp = true),
        )
    }

    @Test
    fun closedGateEnginesDown_waitOnly() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.WaitOnly,
            w.decide(mayStartVpn = false, enginesUp = false),
        )
    }

    @Test
    fun openGate_tick() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.Tick,
            w.decide(mayStartVpn = true, enginesUp = false),
        )
    }

    @Test
    fun backoffStepsThenCap() {
        val w = WanGateWatchdog()
        assertEquals(5_000L, w.nextBackoffMs())
        assertEquals(10_000L, w.nextBackoffMs())
        assertEquals(20_000L, w.nextBackoffMs())
        assertEquals(60_000L, w.nextBackoffMs())
        assertEquals(60_000L, w.nextBackoffMs())
    }

    @Test
    fun gateOpenResetsBackoff() {
        val w = WanGateWatchdog()
        w.nextBackoffMs()
        w.nextBackoffMs()
        w.onGateOpen()
        assertEquals(5_000L, w.nextBackoffMs())
    }

    @Test
    fun successfulTunnelResetsBackoff() {
        val w = WanGateWatchdog()
        w.nextBackoffMs()
        w.onSuccessfulTunnel()
        assertEquals(5_000L, w.nextBackoffMs())
    }
}
