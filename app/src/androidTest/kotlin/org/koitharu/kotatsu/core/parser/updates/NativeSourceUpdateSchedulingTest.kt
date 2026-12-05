package org.koitharu.kotatsu.core.parser.updates

import android.app.Application
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.prefs.AppSettings
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.TimeUnit
import javax.inject.Provider

@RunWith(AndroidJUnit4::class)
class NativeSourceUpdateSchedulingTest {
    @Test fun disablingNativeUpdatesKeepsExtensionChecksWithoutInitializingNativeTrust() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(AppSettings.KEY_NATIVE_PARSER_UPDATES, false)
            .putBoolean(AppSettings.KEY_AUTO_PLUGINS, true)
            .putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, false).commit()
        val work = try { WorkManager.getInstance(context) }
        catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
            WorkManager.getInstance(context)
        }
        val settings = AppSettings(context)
        val updates = NativeParserUpdates(context, settings, work,
            Provider { error("Scheduling must not create an HTTP client") },
            Provider { error("Scheduling must not run extension discovery") },
            Provider { error("Scheduling must not inspect live connectivity") })
        updates.reschedule()
        val requests = work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS)
        assertEquals(1, requests.size)
        assertEquals(NetworkType.CONNECTED, requests.single().constraints.requiredNetworkType)
        assertEquals(1, work.getWorkInfosForUniqueWork("native_parser_updates").get(10, TimeUnit.SECONDS).size)
        assertFalse(java.io.File(context.noBackupFilesDir, "native-parser-trust.json").exists())
        prefs.edit().putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, true).commit()
        updates.reschedule(onAppStart = true, replacePending = true)
        val wifi = work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS)
            .single { !it.state.isFinished }
        assertEquals(NetworkType.UNMETERED, wifi.constraints.requiredNetworkType)
        prefs.edit().putBoolean(AppSettings.KEY_UPDATE_CHECKS_WIFI, false).commit()
        updates.reschedule(onAppStart = true, replacePending = true)
        val mobile = work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS)
            .single { !it.state.isFinished }
        assertEquals(NetworkType.CONNECTED, mobile.constraints.requiredNetworkType)
        assertNotEquals(wifi.id, mobile.id)
        assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfoById(wifi.id).get(10, TimeUnit.SECONDS)!!.state)
        prefs.edit().putBoolean(AppSettings.KEY_AUTO_PLUGINS, false)
            .putBoolean(AppSettings.KEY_NATIVE_PARSER_UPDATES, false).commit()
        updates.reschedule()
        assertTrue(work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS)
            .all { it.state == WorkInfo.State.CANCELLED })
    }
}
