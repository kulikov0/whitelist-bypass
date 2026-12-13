package wlp.car.prefs

import android.content.Context

object Prefs {
    private const val FILE = "wlp_prefs"
    private const val KEY_SLUG = "slug"
    private const val KEY_FORCE = "force_mode"
    private const val KEY_FAKE_DIRECT_OK = "fake_direct_ok"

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
}
