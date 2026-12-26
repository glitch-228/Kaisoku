package org.koitharu.kotatsu.settings

import android.annotation.SuppressLint
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import androidx.test.annotation.UiThreadTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.settings.search.SettingsSearchHelper

class SettingsSectionsTest {
    private val context: Context
        get() = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_Kotatsu)

    @Test
    @UiThreadTest
    @SuppressLint("RestrictedApi") // Fixture attaches a native tree without starting the app's settings activity.
    fun sectionsKeepTheFullDependencyTreeAndRestoreDeepLinks() {
        val context = context
        val manager = PreferenceManager(context).apply { sharedPreferencesName = "settings_sections_fixture" }
        val root = manager.inflateFromResource(context, R.xml.pref_reader, null)
        manager.setPreferences(root)
        root.onAttached()
        try {
            val section = SettingsSections.resolve(root, null, "reader_hold_left")
            assertEquals("section_reader_holdscroll", section.key)
            val adapter = PreferenceGroupAdapter(section)
            assertTrue(adapter.getPreferenceAdapterPosition("reader_hold_left") >= 0)
            assertEquals(-1, adapter.getPreferenceAdapterPosition("translate_provider"))
            assertNotNull(root.findPreference<Preference>("translate_provider"))
            val enabled = root.findPreference<TwoStatePreference>("reader_hold_scroll")!!
            enabled.isChecked = false
            assertFalse(root.findPreference<Preference>("reader_hold_left")!!.isEnabled)
            enabled.isChecked = true
            assertTrue(root.findPreference<Preference>("reader_hold_left")!!.isEnabled)
            assertSame(section, SettingsSections.resolve(root, section.key, null))
            assertSame(root, SettingsSections.resolve(root, "obsolete_section", null))
            assertSame(root, SettingsSections.resolve(root, "translate_provider", null))
        } finally {
            root.onDetached()
            context.deleteSharedPreferences("settings_sections_fixture")
        }
    }

    @Test
    @UiThreadTest
    fun searchUsesTheSameSectionRoutesAndKeepsProviderFieldsSearchable() {
        val results = SettingsSearchHelper(context).inflatePreferences()
        assertEquals("section_reader_translation", results.single { it.key == "translate_model" }.sectionKey)
        assertEquals("section_appearance_themes", results.single { it.key == "color_theme" }.sectionKey)
        assertEquals("section_sources_content", results.single { it.key == "no_nsfw" }.sectionKey)
        assertEquals(SyncSettingsFragment::class.java, results.single { it.key == "drive_sync_now" }.fragmentClass)
        val services = PreferenceManager(context).inflateFromResource(context, R.xml.pref_services, null)
        val sync = services.findPreference<Preference>("sync_settings")!!
        assertSame(services, sync.parent)
        assertEquals(SyncSettingsFragment::class.java.name, sync.fragment)
        assertTrue(results.single { it.key == "reader_hold_left" }.breadcrumbs.any { it.contains("Controls") })
        val root = PreferenceManager(context).inflateFromResource(context, R.xml.pref_appearance, null)
        assertNotNull(root.findPreference<Preference>("nav_main")?.fragment)
        val keys = mutableListOf<String>()
        fun collect(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) {
                val pref = group.getPreference(i)
                pref.key?.let(keys::add)
                if (pref is PreferenceGroup) collect(pref)
            }
        }
        collect(root)
        assertEquals(keys.size, keys.toSet().size)
    }
}
