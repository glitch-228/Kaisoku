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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = Application::class)
class NativeSourceUpdateSchedulingTest {
    @Test fun disablingNativeUpdatesKeepsExtensionChecksWithoutInitializingNativeTrust() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean(AppSettings.KEY_NATIVE_PARSER_UPDATES, false)
            .putBoolean(AppSettings.KEY_AUTO_PLUGINS, true).commit()
        val work = try { WorkManager.getInstance(context) }
        catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
            WorkManager.getInstance(context)
        }
        val settings = AppSettings(context)
        val updates = NativeParserUpdates(context, settings, work,
            Provider { error("Scheduling must not create an HTTP client") },
            Provider { error("Scheduling must not run extension discovery") })
        updates.reschedule()
        val requests = work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS)
        assertEquals(1, requests.size)
        assertEquals(NetworkType.UNMETERED, requests.single().constraints.requiredNetworkType)
        assertEquals(1, work.getWorkInfosForUniqueWork("native_parser_updates").get(10, TimeUnit.SECONDS).size)
        assertFalse(java.io.File(context.noBackupFilesDir, "native-parser-trust.json").exists())
        prefs.edit().putBoolean(AppSettings.KEY_AUTO_PLUGINS, false)
            .putBoolean(AppSettings.KEY_NATIVE_PARSER_UPDATES, false).commit()
        updates.reschedule()
        assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfosForUniqueWork("native_parser_updates_now").get(10, TimeUnit.SECONDS).single().state)
    }
}
