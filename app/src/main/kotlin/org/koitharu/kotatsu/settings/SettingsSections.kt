package org.koitharu.kotatsu.settings

import androidx.preference.Preference
import androidx.preference.PreferenceScreen

/** Routes are defined by the native XML tree, shared by navigation and settings search. */
object SettingsSections {

    const val ARG_SECTION = "settings_section"
    private const val SECTION_MARKER = "kaisoku_settings_section"

    fun isSection(preference: Preference): Boolean =
        preference is PreferenceScreen && preference.fragment == null &&
            preference.peekExtras()?.getBoolean(SECTION_MARKER) == true

    fun containing(preference: Preference): PreferenceScreen? {
        var parent = preference.parent
        while (parent != null) {
            if (isSection(parent)) return parent as PreferenceScreen
            parent = parent.parent
        }
        return null
    }

    fun resolve(root: PreferenceScreen, section: String?, preference: String?): PreferenceScreen {
        val requested = section?.let { root.findPreference<Preference>(it) } as? PreferenceScreen
        if (requested != null && isSection(requested)) return requested
        // Existing callers with only a preference key still land on the correct task page.
        val target = preference?.let { root.findPreference<Preference>(it) }
        return target?.let(::containing) ?: root
    }
}
