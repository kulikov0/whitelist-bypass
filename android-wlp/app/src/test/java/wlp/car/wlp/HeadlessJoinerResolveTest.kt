package wlp.car.wlp

import org.junit.Assert.assertEquals
import org.junit.Test

class HeadlessJoinerResolveTest {
    @Test
    fun blankHostDoesNotBecomeLoopback() {
        assertEquals("", HeadlessJoiner.resolveHost(""))
        assertEquals("", HeadlessJoiner.resolveHost("   "))
    }
}
