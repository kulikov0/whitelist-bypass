package wlp.car.orch

enum class WanGateAction {
    TeardownAndWait,
    WaitOnly,
    Tick,
}

/**
 * Fail-safe policy: closed WAN gate tears down engines; backoff while waiting.
 */
class WanGateWatchdog {
    private var backoffIndex = 0
    private val steps = longArrayOf(5_000L, 10_000L, 20_000L, 60_000L)

    fun decide(mayStartVpn: Boolean, enginesUp: Boolean): WanGateAction =
        when {
            mayStartVpn -> WanGateAction.Tick
            enginesUp -> WanGateAction.TeardownAndWait
            else -> WanGateAction.WaitOnly
        }

    fun nextBackoffMs(): Long {
        val ms = steps[backoffIndex.coerceAtMost(steps.lastIndex)]
        if (backoffIndex < steps.lastIndex) backoffIndex++
        return ms
    }

    fun onGateOpen() {
        backoffIndex = 0
    }

    fun onSuccessfulTunnel() {
        backoffIndex = 0
    }
}
