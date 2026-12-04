package org.koitharu.kotatsu.core.parser.updates

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.work.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.parsers.NativeParserApi
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class NativeParserUpdates @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: AppSettings,
    private val workManager: WorkManager,
    @BaseHttpClient private val baseClient: Provider<OkHttpClient>,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val mutex = Mutex()
    private val store by lazy { NativeParserStore(File(context.codeCacheDir, "native-parsers"),
        File(context.noBackupFilesDir, "native-parser-trust.json"), NativeParserRuntime::isMapped) }
    private val knownSources by lazy { MangaParserSource.entries.mapTo(HashSet()) { it.name } }
    private val reportValue = MutableStateFlow("")
    val report = reportValue.asStateFlow()
    private var initialized = false

    private val transport by lazy { NativeParserTransport(NativeParserTransport.strictClient(baseClient.get())) }

    fun initialize() {
        if (initialized || Build.VERSION.SDK_INT < 26) return
        initialized = true
        settings.subscribe(this)
        launchSafely {
            mutex.withLock {
                if (settings.isNativeParserUpdatesEnabled) bootstrap()
                else NativeParserRuntime.activate(emptyList(), { _, _ -> }, { })
            }
            reschedule()
        }
    }

    private suspend fun bootstrap() {
        val bundles = ArrayList<NativeParserRuntime.Loaded>()
        val failures = ArrayList<String>()
        try {
            store.prune(NativeParserApi.CONTRACT)
            for (repository in store.repositories().filter { it.enabled }) {
                try {
                    val (manifest, files) = store.installed(repository, NativeParserApi.CONTRACT) ?: continue
                    if (!store.pendingAttempt(repository, NativeParserApi.CONTRACT, manifest.version)) {
                        failures += "${repository.title}: update disabled after repeated interrupted starts"
                        continue
                    }
                    val bundle = try {
                        NativeParserRuntime.Loaded(repository, manifest, files, context.classLoader)
                    } catch (error: Exception) {
                        store.rejected(repository, manifest.contract, manifest.version)
                        throw error
                    } catch (error: LinkageError) {
                        store.rejected(repository, manifest.contract, manifest.version)
                        throw IOException("Downloaded parser cannot link to this APK", error)
                    }
                    bundles += bundle
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { failures += "${repository.title}: ${error.message}" }
            }
            val activated = NativeParserRuntime.activate(bundles,
                reject = { bundle, error ->
                    launchSafely {
                        store.rejected(bundle.repository, bundle.manifest.contract, bundle.manifest.version)
                        publish("${bundle.repository.title}: ${error.stackTraceToString().nativeParserDiagnostic()}")
                    }
                }, fatal = { bundle -> store.rejected(bundle.repository, bundle.manifest.contract, bundle.manifest.version) },
            )
            if (activated && bundles.isNotEmpty()) {
                launchSafely {
                    delay(30_000)
                    for (bundle in bundles) store.healthy(bundle.repository, bundle.manifest.contract)
                }
            } else if (!activated) {
                // Losing the startup race never executed these parsers; it is not a failed start.
                for (bundle in bundles) store.healthy(bundle.repository, bundle.manifest.contract)
            }
            if (failures.isNotEmpty()) publish(failures.joinToString("\n"))
            else reportValue.value = if (!activated && bundles.isNotEmpty()) "Parser updates are ready; restart Kaisoku to use them" else store.report()
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { reportValue.value = error.stackTraceToString().nativeParserDiagnostic().take(32 * 1024) }
    }

    internal suspend fun repositories(): List<NativeParserRepository> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 26) emptyList() else store.repositories()
    }

    internal suspend fun preview(url: String): Pair<NativeParserRepository, NativeParserManifest> = withContext(Dispatchers.IO) {
        val repository = NativeParserRepository.descriptor(transport.bytes(checkedParserUrl(url), 64 * 1024), url)
        val envelope = transport.bytes(checkedParserUrl(repository.manifestUrl), NativeParserManifest.MAX_MANIFEST_BYTES)
        repository to NativeParserManifest.read(envelope, repository, NativeParserApi.CONTRACT, knownSources)
    }

    internal suspend fun trust(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        store.trust(repository)
        reschedule()
    }

    internal suspend fun remove(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        store.remove(repository.id)
        store.prune(NativeParserApi.CONTRACT)
        reschedule()
    }

    internal suspend fun prioritize(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        store.prioritize(repository.id)
        publish("Repository priority saved; restart Kaisoku to apply it")
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (key == null || key == AppSettings.KEY_NATIVE_PARSER_UPDATES || key == AppSettings.KEY_NATIVE_PARSER_WIFI) {
            launchSafely { reschedule() }
        }
    }

    suspend fun reschedule() {
        if (Build.VERSION.SDK_INT < 26) return
        if (!settings.isNativeParserUpdatesEnabled || store.repositories().none { it.enabled }) {
            workManager.cancelUniqueWork(WORK)
            workManager.cancelUniqueWork(NOW)
            return
        }
        val constraints = constraints()
        workManager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<NativeParserUpdateWorker>(6, TimeUnit.HOURS)
                .setInitialDelay(6, TimeUnit.HOURS).setConstraints(constraints).build())
    }

    fun checkNow() {
        if (Build.VERSION.SDK_INT < 26 || !settings.isNativeParserUpdatesEnabled) return
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NativeParserUpdateWorker>().setConstraints(constraints())
                .setInputData(workDataOf("force" to true)).build())
    }

    private fun constraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (settings.isNativeParserUpdatesWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    suspend fun refresh(force: Boolean): Unit = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 26 || !settings.isNativeParserUpdatesEnabled) return@withContext
        mutex.withLock {
            val results = ArrayList<String>()
            try { withTimeout(5 * 60_000L) {
                for (repository in store.repositories().filter { it.enabled }) {
                    if (!settings.isNativeParserUpdatesEnabled) break
                    if (!store.beginCheck(repository, System.currentTimeMillis(), force)) continue
                    try {
                        val envelope = transport.bytes(checkedParserUrl(repository.manifestUrl), NativeParserManifest.MAX_MANIFEST_BYTES)
                        val manifest = NativeParserManifest.read(envelope, repository, NativeParserApi.CONTRACT, knownSources)
                        store.validateCandidate(repository, manifest)
                        val current = try { store.installed(repository, NativeParserApi.CONTRACT) } catch (_: Exception) { null }
                        if (current?.first?.version == manifest.version && current.first.payloadSha256 == manifest.payloadSha256) {
                            results += "${repository.title}: up to date"
                            continue
                        }
                        val temporary = File.createTempFile("native-parser-", ".zip", context.codeCacheDir)
                        try {
                            transport.fetch(checkedParserUrl(manifest.archive), manifest.size) { stream ->
                                temporary.outputStream().use { output -> NativeParserTransport.copyBounded(stream, manifest.size) { bytes, count -> output.write(bytes, 0, count) } }
                            }
                            currentCoroutineContext().ensureActive()
                            if (!settings.isNativeParserUpdatesEnabled) break
                            runInterruptible(Dispatchers.IO) { store.install(repository, manifest, envelope, temporary) }
                            results += "${repository.title}: update ready; restart Kaisoku to use it"
                        } finally { temporary.delete() }
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { results += "${repository.title}: ${error.stackTraceToString().nativeParserDiagnostic().take(4000)}" }
                }
            } } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                results += "Repository checks reached their time limit; completed updates were retained"
            }
            if (results.isNotEmpty()) publish(results.joinToString("\n\n"))
            store.prune(NativeParserApi.CONTRACT)
        }
    }

    internal fun reportFailure(error: Exception) {
        // A full/corrupt private store must disable updates, never crash ordinary source browsing.
        reportValue.value = error.stackTraceToString().nativeParserDiagnostic().take(32 * 1024)
    }

    private fun launchSafely(block: suspend () -> Unit) = processLifecycleScope.launch(Dispatchers.IO) {
        try { block() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { reportFailure(error) }
    }

    private fun publish(message: String) {
        val safe = message.nativeParserDiagnostic().take(32 * 1024)
        store.recordReport(safe)
        reportValue.value = safe
    }

    companion object {
        private const val WORK = "native_parser_updates"
        private const val NOW = "native_parser_updates_now"
    }
}

class NativeParserUpdateWorker(context: Context, parameters: WorkerParameters, private val updates: NativeParserUpdates) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        return try { updates.refresh(inputData.getBoolean("force", false)); Result.success() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { updates.reportFailure(error); Result.failure() }
    }
}
