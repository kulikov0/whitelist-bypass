package wlp.car.orch

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeLabelsTest {
    @Test
    fun offWhenDisabled() {
        assertEquals(
            RuntimeActivity.OFF,
            RuntimeLabels.fromMode(enabled = false, waitingWan = true, mode = Mode.DIRECT, lastError = ""),
        )
    }

    @Test
    fun waitingWanTakesPriorityWhenEnabled() {
        assertEquals(
            RuntimeActivity.WAITING_WAN,
            RuntimeLabels.fromMode(enabled = true, waitingWan = true, mode = Mode.OFFLINE, lastError = ""),
        )
    }

    @Test
    fun mapsModes() {
        assertEquals(
            RuntimeActivity.DIRECT,
            RuntimeLabels.fromMode(enabled = true, waitingWan = false, mode = Mode.DIRECT, lastError = ""),
        )
        assertEquals(
            RuntimeActivity.WLP,
            RuntimeLabels.fromMode(enabled = true, waitingWan = false, mode = Mode.WLP, lastError = ""),
        )
        assertEquals(
            RuntimeActivity.STARTING,
            RuntimeLabels.fromMode(enabled = true, waitingWan = false, mode = Mode.CONNECTING, lastError = ""),
        )
        assertEquals(
            RuntimeActivity.ERROR,
            RuntimeLabels.fromMode(enabled = true, waitingWan = false, mode = Mode.OFFLINE, lastError = "boom"),
        )
    }
}
