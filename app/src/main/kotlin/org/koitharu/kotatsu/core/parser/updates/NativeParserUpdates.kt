package org.koitharu.kotatsu.core.parser.updates

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.work.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.UpdateCheckPolicy
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.parsers.NativeParserApi
import org.koitharu.kotatsu.parsers.NativeModuleApiV2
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
    private val extensions: Provider<org.koitharu.kotatsu.settings.sources.manage.plugins.UpdatePluginsProvider>,
    private val networkState: Provider<NetworkState>,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val mutex = Mutex()
    private val scheduleMutex = Mutex()
    private val store by lazy { NativeParserStore(File(context.noBackupFilesDir, "native-parsers"),
        File(context.noBackupFilesDir, "native-parser-trust.json"),
        legacyCodeRoot = File(context.codeCacheDir, "native-parsers"),
        isMapped = { NativeParserRuntime.isMapped(it) || NativeModuleRuntime.isMapped(it) }) }
    private val knownSources by lazy { MangaParserSource.entries.mapTo(HashSet()) { it.name } }
    private val reportValue = MutableStateFlow("")
    val report = reportValue.asStateFlow()
    private val restartRequiredValue = MutableStateFlow(false)
    val restartRequired = restartRequiredValue.asStateFlow()
    private var initialized = false
    private val nativeEnabledAtStart = settings.isNativeParserUpdatesEnabled

    private val transport by lazy { NativeParserTransport(NativeParserTransport.strictClient(baseClient.get())) }

    fun initialize() {
        if (initialized) return
        initialized = true
        NativeModuleCatalogue.publish(emptyList())
        settings.subscribe(this)
        launchSafely {
            mutex.withLock {
                if (Build.VERSION.SDK_INT < 26) {
                    NativeParserRuntime.activate(emptyList(), { _, _ -> }, { })
                    NativeModuleRuntime.activate(emptyList(), { _, _ -> }, { })
                } else if (settings.isNativeParserUpdatesEnabled) bootstrap()
                else {
                    try { loadCatalogueOnly() } finally {
                        NativeParserRuntime.activate(emptyList(), { _, _ -> }, { })
                        NativeModuleRuntime.activate(emptyList(), { _, _ -> }, { })
                    }
                }
            }
            reschedule(onAppStart = true)
        }
    }

    private fun contract(repository: NativeParserRepository): String =
        if (repository.format == 1) NativeParserApi.CONTRACT else NativeModuleApiV2.CONTRACT

    private val contracts get() = setOf(NativeParserApi.CONTRACT, NativeModuleApiV2.CONTRACT)

    private fun ensureOfficialRepositories() {
        val known = store.repositories().mapTo(HashSet()) { it.id }
        for (repository in OfficialSourceFeed.repositories) if (repository.id !in known) store.trust(repository)
    }

    private fun loadCatalogueOnly(): List<org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor> {
        ensureOfficialRepositories()
        val catalogue = LinkedHashMap<String, org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor>()
        for (repository in store.repositories().filter { it.enabled && it.format == 2 && it.kind == "sources" }) {
            try {
                store.catalogue(repository, contract(repository), BundledSourceUpdates.version(repository, contract(repository)))
                    .forEach { catalogue.putIfAbsent(it.id, it) }
            }
            catch (error: Exception) { reportFailure(error) }
        }
        return catalogue.values.toList().also(NativeModuleCatalogue::publish)
    }

    private suspend fun bootstrap() {
        val legacy = ArrayList<NativeParserRuntime.Loaded>()
        val modules = ArrayList<NativeModuleRuntime.Loaded>()
        val failures = ArrayList<String>()
        try {
            val cached = loadCatalogueOnly()
            store.prune(contracts)
            for (repository in store.repositories().filter { it.enabled }) {
                val api = contract(repository)
                // A failed latest generation can retry the previous healthy one, never an arbitrary older download.
                for (attempt in 0..1) {
                    val installed = try { store.installed(repository, api) }
                    catch (error: Exception) { failures += "${repository.title}: ${error.message}"; break }
                    val (manifest, files) = installed ?: break
                    if (BundledSourceUpdates.covers(repository, manifest)) break
                    if (!store.pendingAttempt(repository, api, manifest.version)) continue
                    try {
                        if (manifest.format == 1) legacy += NativeParserRuntime.Loaded(repository, manifest, files, context.classLoader)
                        else modules += NativeModuleRuntime.Loaded(repository, manifest, files, context.classLoader)
                        break
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        store.rejected(repository, api, manifest.version)
                        failures += "${repository.title}: ${error.message}"
                    } catch (error: LinkageError) {
                        store.rejected(repository, api, manifest.version)
                        failures += "${repository.title}: downloaded module cannot link to this APK"
                    }
                }
            }
            val legacyActive = NativeParserRuntime.activate(legacy,
                reject = { bundle, error -> reject(bundle.repository, bundle.manifest, error) },
                fatal = { bundle -> store.rejected(bundle.repository, bundle.manifest.contract, bundle.manifest.version) })
            val modulesActive = NativeModuleRuntime.activate(modules,
                reject = { bundle, error -> reject(bundle.repository, bundle.manifest, error) },
                onFatal = { bundle -> store.rejected(bundle.repository, bundle.manifest.contract, bundle.manifest.version) })
            restartRequiredValue.value = (!legacyActive && legacy.isNotEmpty()) || (!modulesActive && modules.isNotEmpty())
            val active = NativeModuleRuntime.catalogue()
            NativeModuleCatalogue.publish((active + cached).distinctBy { it.id })
            launchSafely {
                delay(30_000)
                if (legacyActive) legacy.forEach { store.healthy(it.repository, it.manifest.contract) }
                if (modulesActive) modules.forEach { store.healthy(it.repository, it.manifest.contract) }
            }
            if (failures.isNotEmpty()) publish(failures.joinToString("\n"))
            else reportValue.value = if ((!legacyActive && legacy.isNotEmpty()) || (!modulesActive && modules.isNotEmpty()))
                "Source updates are ready; restart Kaisoku to use them" else store.report()
        } finally {
            // Corrupt local state cannot leave every native browsing operation waiting forever.
            NativeModuleRuntime.activate(emptyList(), { _, _ -> }, { })
        }
    }

    private fun reject(repository: NativeParserRepository, manifest: NativeParserManifest, error: Throwable) {
        launchSafely {
            store.rejected(repository, manifest.contract, manifest.version)
            publish("${repository.title}: ${error.stackTraceToString().nativeParserDiagnostic()}")
        }
    }

    internal suspend fun repositories(): List<NativeParserRepository> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 26) emptyList() else store.repositories()
    }

    internal suspend fun preview(url: String): Pair<NativeParserRepository, NativeParserManifest> = withContext(Dispatchers.IO) {
        val repository = NativeParserRepository.descriptor(transport.bytes(checkedParserUrl(url), 64 * 1024), url)
        val envelope = transport.bytes(checkedParserUrl(repository.manifestUrl), NativeParserManifest.MAX_MANIFEST_BYTES)
        repository to NativeParserManifest.read(envelope, repository, contract(repository), knownSources)
    }

    internal suspend fun trust(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        store.trust(repository)
        restartRequiredValue.value = true
        reschedule()
    }

    internal suspend fun remove(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        if (repository.id in OfficialSourceFeed.repositories.map { it.id }) store.trust(repository.copy(enabled = false))
        else store.remove(repository.id)
        store.prune(contracts)
        restartRequiredValue.value = true
        reschedule()
    }

    internal suspend fun prioritize(repository: NativeParserRepository) = withContext(Dispatchers.IO) {
        store.prioritize(repository.id)
        restartRequiredValue.value = true
        publish("Repository priority saved; restart Kaisoku to apply it")
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (key == null || key == AppSettings.KEY_NATIVE_PARSER_UPDATES || key == AppSettings.KEY_NATIVE_PARSER_WIFI ||
            key == AppSettings.KEY_UPDATE_CHECKS_WIFI || key == AppSettings.KEY_AUTO_PLUGINS) {
            launchSafely {
                if (key == AppSettings.KEY_NATIVE_PARSER_UPDATES &&
                    settings.isNativeParserUpdatesEnabled != nativeEnabledAtStart) restartRequiredValue.value = true
                // Replace pending constraints atomically; cancel followed by KEEP can retain old Wi-Fi-only work.
                reschedule(onAppStart = true, replacePending = true)
            }
        }
    }

    suspend fun reschedule(onAppStart: Boolean = false, replacePending: Boolean = false): Unit = scheduleMutex.withLock {
        val nativeEnabled = Build.VERSION.SDK_INT >= 26 && settings.isNativeParserUpdatesEnabled && store.repositories().any { it.enabled }
        if (!nativeEnabled && !settings.isAutoPluginsEnabled) {
            workManager.cancelUniqueWork(WORK).result.await()
            workManager.cancelUniqueWork(NOW).result.await()
            return@withLock
        }
        val constraints = constraints()
        workManager.enqueueUniqueWork(NOW, if (replacePending) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NativeParserUpdateWorker>().setConstraints(constraints)
                .setInputData(workDataOf("force" to onAppStart)).build()).result.await()
        workManager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<NativeParserUpdateWorker>(6, TimeUnit.HOURS)
                .setInitialDelay(6, TimeUnit.HOURS).setConstraints(constraints).build()).result.await()
        Unit
    }

    fun checkNow() {
        launchSafely {
            reschedule(onAppStart = true, replacePending = true)
            refresh(force = true)
        }
    }

    suspend fun checkOnAppStart() {
        reschedule(onAppStart = true)
        // Foreground checks need not wait for Android to dispatch its durable background job.
        refresh(force = true)
    }

    private fun constraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (settings.isUpdateChecksWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    private fun networkPermitted(): Boolean = networkState.get().let { network ->
        network.value && UpdateCheckPolicy.allows(settings.isUpdateChecksWifiOnly, network.isMetered())
    }

    suspend fun refresh(force: Boolean): Unit = withContext(Dispatchers.IO) {
        if ((Build.VERSION.SDK_INT < 26 || !settings.isNativeParserUpdatesEnabled) && !settings.isAutoPluginsEnabled) return@withContext
        mutex.withLock {
            if (!networkPermitted()) return@withLock
            val results = ArrayList<String>()
            try { withTimeout(5 * 60_000L) {
                if (settings.isAutoPluginsEnabled) {
                    try { results += extensions.get().runAutoUpdate(settings, force) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) { results += "Extensions: ${error.stackTraceToString().nativeParserDiagnostic().take(4000)}" }
                }
                val repositories = if (Build.VERSION.SDK_INT >= 26 && settings.isNativeParserUpdatesEnabled) store.repositories() else emptyList()
                for (repository in repositories.filter { it.enabled }) {
                    if (!settings.isNativeParserUpdatesEnabled || !networkPermitted()) break
                    if (!store.beginCheck(repository, System.currentTimeMillis(), force)) continue
                    try {
                        val envelope = transport.bytes(checkedParserUrl(repository.manifestUrl), NativeParserManifest.MAX_MANIFEST_BYTES)
                        val manifest = NativeParserManifest.read(envelope, repository, contract(repository), knownSources)
                        store.validateCandidate(repository, manifest)
                        if (BundledSourceUpdates.covers(repository, manifest)) {
                            results += "${repository.title}: included in this app version"
                            continue
                        }
                        val current = try { store.installed(repository, contract(repository)) } catch (_: Exception) { null }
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
                            restartRequiredValue.value = true
                            results += "${repository.title}: update ready; restart Kaisoku to use it"
                        } finally { temporary.delete() }
                    } catch (error: CancellationException) { throw error }
                    catch (error: SourceUpdateBackoff) {
                        store.defer(repository, System.currentTimeMillis(), error.retryMillis)
                        results += "${repository.title}: ${error.message}"
                    }
                    catch (error: Exception) { results += "${repository.title}: ${error.stackTraceToString().nativeParserDiagnostic().take(4000)}" }
                }
            } } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                results += "Repository checks reached their time limit; completed updates were retained"
            }
            if (results.isNotEmpty()) publish(results.joinToString("\n\n"))
            if (Build.VERSION.SDK_INT >= 26) store.prune(contracts)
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
        if (Build.VERSION.SDK_INT >= 26) store.recordReport(safe)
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
