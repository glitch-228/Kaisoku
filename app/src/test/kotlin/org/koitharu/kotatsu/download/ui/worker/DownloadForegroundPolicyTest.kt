package org.koitharu.kotatsu.download.ui.worker

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config
import android.app.Application
import java.io.IOException

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadForegroundPolicyTest {
    @Test fun actualAndroidRefusalHasOnlyThreeTotalAttempts() {
        val refused = refusal()
        assertTrue(DownloadForegroundPolicy.canRetry(refused, 31, 0))
        assertTrue(DownloadForegroundPolicy.canRetry(IOException(refused), 35, 1))
        assertFalse(DownloadForegroundPolicy.canRetry(refused, 35, 2))
        assertFalse(DownloadForegroundPolicy.canRetry(refused, 26, 0))
    }

    @Test fun cancellationPermissionsAndUnrelatedErrorsNeverBecomeBackgroundDownloads() {
        val refused = refusal()
        assertFalse(DownloadForegroundPolicy.canRetry(CancellationException("stopped").apply { initCause(refused) }, 35, 0))
        assertFalse(DownloadForegroundPolicy.canRetry(SecurityException(refused), 35, 0))
        assertFalse(DownloadForegroundPolicy.canRetry(IllegalStateException("Foreground service could not start"), 35, 0))
        assertFalse(DownloadForegroundPolicy.canRetry(IOException("offline"), 35, 0))
    }

    @Test fun causeInspectionIsBounded() {
        var error: Throwable = refusal()
        repeat(30) { error = IOException(error) }
        assertFalse(DownloadForegroundPolicy.canRetry(error, 35, 0))
    }

    private fun refusal(): Throwable = Class.forName("android.app.ForegroundServiceStartNotAllowedException")
        .getConstructor(String::class.java).newInstance("background") as Throwable
}
