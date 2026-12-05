package org.koitharu.kotatsu.core.prefs

import android.content.SharedPreferences

/** One network preference for automatic app and source checks, including old source-only choices. */
internal object UpdateCheckPolicy {
    fun migrate(preferences: SharedPreferences) {
        if (!preferences.contains(AppSettings.KEY_UPDATE_CHECKS_WIFI) &&
            preferences.contains(AppSettings.KEY_NATIVE_PARSER_WIFI)) {
            preferences.edit().putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI,
                preferences.getBoolean(AppSettings.KEY_NATIVE_PARSER_WIFI, false)).apply()
        }
    }

    fun wifiOnly(preferences: SharedPreferences): Boolean = preferences.getBoolean(
        AppSettings.KEY_UPDATE_CHECKS_WIFI,
        preferences.getBoolean(AppSettings.KEY_NATIVE_PARSER_WIFI, false),
    )

    fun allows(wifiOnly: Boolean, metered: Boolean): Boolean = !wifiOnly || !metered
}
