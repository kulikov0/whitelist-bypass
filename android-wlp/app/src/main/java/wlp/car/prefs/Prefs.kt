package wlp.car.prefs

import android.content.Context

object Prefs {
    private const val FILE = "wlp_prefs"
    private const val KEY_SLUG = "slug"
    private const val KEY_FORCE = "force_mode"
    private const val KEY_FAKE_DIRECT_OK = "fake_direct_ok"
    private const val KEY_SHARE_VPN_HOTSPOT = "share_vpn_hotspot"
    private const val KEY_WLP_ENABLED = "wlp_enabled"

    fun slug(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_SLUG, "admin-car") ?: "admin-car"

    fun setSlug(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SLUG, value.trim().ifEmpty { "admin-car" })
            .apply()
    }

    /** empty | direct | wlp */
    fun forceMode(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_FORCE, "") ?: ""

    fun setForceMode(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FORCE, value)
            .apply()
    }

    fun fakeDirectOk(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_FAKE_DIRECT_OK, true)

    fun setFakeDirectOk(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FAKE_DIRECT_OK, value)
            .apply()
    }

    /**
     * When true, hotspot clients go through VPN (needs Magisk/su).
     * Default false: SoftAP guests get operator internet unless the user opts in.
     */
    internal fun shareVpnToHotspotDefault(): Boolean = false

    fun shareVpnToHotspot(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHARE_VPN_HOTSPOT, shareVpnToHotspotDefault())

    fun setShareVpnToHotspot(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHARE_VPN_HOTSPOT, value)
            .apply()
    }

    /**
     * Master bypass switch. Default false: stock networking, no orchestrator/VPN.
     */
    internal fun wlpEnabledDefault(): Boolean = false

    fun wlpEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_WLP_ENABLED, wlpEnabledDefault())

    fun setWlpEnabled(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WLP_ENABLED, value)
            .apply()
    }
}
