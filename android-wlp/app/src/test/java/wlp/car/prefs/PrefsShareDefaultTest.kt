package wlp.car.prefs

import org.junit.Assert.assertFalse
import org.junit.Test

class PrefsShareDefaultTest {
    @Test
    fun shareVpnToHotspot_defaultsFalse() {
        assertFalse(Prefs.shareVpnToHotspotDefault())
    }
}
