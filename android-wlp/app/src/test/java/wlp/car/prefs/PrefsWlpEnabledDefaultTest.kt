package wlp.car.prefs

import org.junit.Assert.assertFalse
import org.junit.Test

class PrefsWlpEnabledDefaultTest {
    @Test
    fun wlpEnabled_defaultsFalse() {
        assertFalse(Prefs.wlpEnabledDefault())
    }
}
