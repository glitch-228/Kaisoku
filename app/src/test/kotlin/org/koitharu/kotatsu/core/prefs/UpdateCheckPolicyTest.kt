package org.koitharu.kotatsu.core.prefs

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.common.data.MemoryPreferences

class UpdateCheckPolicyTest {
    @Test fun anUnsetPreferenceKeepsAppChecksAvailableOnMobileData() {
        val preferences = MemoryPreferences()
        UpdateCheckPolicy.migrate(preferences)
        assertFalse(UpdateCheckPolicy.wifiOnly(preferences))
        assertTrue(UpdateCheckPolicy.allows(UpdateCheckPolicy.wifiOnly(preferences), metered = true))
    }

    @Test fun sourceOnlyChoicesMigrateWithoutOverridingTheSharedChoice() {
        for (old in listOf(false, true)) {
            val preferences = MemoryPreferences()
            preferences.edit().putBoolean(AppSettings.KEY_NATIVE_PARSER_WIFI, old).apply()
            UpdateCheckPolicy.migrate(preferences)
            assertEquals(old, preferences.getBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, !old))
            preferences.edit().putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, !old).apply()
            UpdateCheckPolicy.migrate(preferences)
            assertEquals(!old, UpdateCheckPolicy.wifiOnly(preferences))
        }
    }

    @Test fun turningWifiOnlyOffImmediatelyPermitsMeteredChecksForBothConsumers() {
        val preferences = MemoryPreferences()
        preferences.edit().putBoolean(AppSettings.KEY_NATIVE_PARSER_WIFI, true).apply()
        UpdateCheckPolicy.migrate(preferences)
        assertFalse(UpdateCheckPolicy.allows(UpdateCheckPolicy.wifiOnly(preferences), metered = true))
        assertTrue(UpdateCheckPolicy.allows(UpdateCheckPolicy.wifiOnly(preferences), metered = false))
        preferences.edit().putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, false).apply()
        assertTrue(UpdateCheckPolicy.allows(UpdateCheckPolicy.wifiOnly(preferences), metered = true))
        assertTrue(UpdateCheckPolicy.allows(UpdateCheckPolicy.wifiOnly(preferences), metered = false))
    }
}
