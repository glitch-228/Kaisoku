package org.koitharu.kotatsu.core.parser.updates

import dalvik.system.PathClassLoader
import kotlinx.coroutines.CancellationException
import org.koitharu.kotatsu.parsers.modules.api.*
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Cold-process selection only. Installation never switches a live request to new executable code. */
internal object NativeModuleRuntime {
    class Loaded(
        val repository: NativeParserRepository,
        val manifest: NativeParserManifest,
        val files: List<File>,
        parent: ClassLoader,
        load: (String, ClassLoader, Int, String) -> ClassLoader = { path, host, format, kind ->
            ModuleClassLoader(path, host, format, kind)
        },
    ) {
        init {
            require(manifest.format == 2 && manifest.kind == repository.kind && repository.format == 2)
            OfficialSourceFeed.requirePermitted(repository)
            synchronized(lock) { mapped.addAll(files.map { it.parentFile.canonicalPath }) }
        }
        private val loader = load(files.joinToString(File.pathSeparator) { it.absolutePath }, parent, manifest.format, manifest.kind)
        private val entry = loader.loadClass(NativeParserDex.entryPoint(manifest.format, manifest.kind))
            .also { require(it.classLoader === loader) { "Module entry resolved to bundled code" } }
            .getDeclaredConstructor().newInstance()
        val descriptors = manifest.catalogue.associateBy { it.id }
        val sources: SourceModuleV2? = if (manifest.kind == "sources") (entry as SourceModuleV2).also {
            require(it.apiVersion == 2 && it.catalogue() == manifest.catalogue) { "Signed source catalogue differs from executable code" }
        } else null
        val protection: ProtectionModuleV2? = if (manifest.kind == "protection") (entry as ProtectionModuleV2).also {
            require(it.apiVersion == 2)
        } else null
        private val clients = ConcurrentHashMap<String, SourceClientV2>()
        fun client(id: String, host: HostServicesV2): SourceClientV2 = clients.computeIfAbsent(id) {
            check(id in manifest.sources)
            requireNotNull(sources).create(id, host).also { client -> require(client.sourceId == id) { "Source identity changed" } }
        }
    }

    private class ModuleClassLoader(path: String, parent: ClassLoader, val format: Int, val kind: String) : PathClassLoader(path, parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(this) {
            if (NativeParserDex.owns(name, format, kind)) {
                val type = findLoadedClass(name) ?: findClass(name)
                if (resolve) resolveClass(type)
                type
            } else super.loadClass(name, resolve)
        }
    }

    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    val isReady: Boolean get() = ready.isCompleted
    suspend fun awaitReady() {
        if (kotlinx.coroutines.withTimeoutOrNull(3_000) { ready.await(); true } != true) {
            // A slow/broken startup must not hold ordinary browsing indefinitely.
            activate(emptyList(), { _, _ -> }, { })
        }
    }

    private val lock = Any()
    private val mapped = HashSet<String>()
    private var frozen = false
    private var selected = emptyMap<String, Loaded>()
    private var policy: Loaded? = null
    private var active = emptySet<Loaded>()
    private var rejection: ((Loaded, Throwable) -> Unit)? = null
    private var fatal: ((Loaded) -> Unit)? = null
    private val fatalErrors = java.util.IdentityHashMap<Throwable, Loaded>()

    fun isMapped(directory: File): Boolean = synchronized(lock) { directory.canonicalPath in mapped }
    fun activate(bundles: List<Loaded>, reject: (Loaded, Throwable) -> Unit, onFatal: (Loaded) -> Unit): Boolean = synchronized(lock) {
        if (frozen) return false
        val chosen = LinkedHashMap<String, Loaded>()
        for (bundle in bundles) for (source in bundle.manifest.sources) chosen.putIfAbsent(source, bundle)
        selected = chosen
        policy = bundles.firstOrNull { it.protection != null }
        active = (chosen.values + listOfNotNull(policy)).toSet()
        rejection = reject
        fatal = onFatal
        frozen = true
        ready.complete(Unit)
        true
    }

    fun selected(id: String): Loaded? = synchronized(lock) { selected[id] }
    fun catalogue(): List<SourceDescriptor> = synchronized(lock) {
        selected.map { (id, bundle) -> bundle.descriptors.getValue(id) }
    }
    fun sourceBundles(): List<Loaded> = synchronized(lock) { selected.values.distinct() }
    fun protection(): Loaded? = synchronized(lock) { policy }

    fun quarantine(bundle: Loaded, error: Throwable) {
        val notify = synchronized(lock) {
            if (bundle !in active) return
            active = active - bundle
            selected = selected.filterValues { it !== bundle }
            if (policy === bundle) policy = null
            rejection
        }
        notify?.invoke(bundle, error)
    }

    fun <T> property(bundle: Loaded, block: () -> T): T = try { checkActive(bundle); block() }
    catch (error: CancellationException) { throw error }
    catch (error: org.koitharu.kotatsu.parsers.exception.AuthRequiredException) {
        throw org.koitharu.kotatsu.parsers.exception.AuthRequiredException(org.koitharu.kotatsu.core.model.MangaSource(error.source.name), error)
    }
    catch (error: LinkageError) { quarantine(bundle, error); throw IOException("Source update is incompatible; retry after restart", error) }
    catch (error: Error) { noteFatal(bundle, error); throw error }

    suspend fun <T> operation(bundle: Loaded, block: suspend () -> T): T = try { checkActive(bundle); block() }
    catch (error: CancellationException) { throw error }
    catch (error: org.koitharu.kotatsu.parsers.exception.AuthRequiredException) {
        throw org.koitharu.kotatsu.parsers.exception.AuthRequiredException(org.koitharu.kotatsu.core.model.MangaSource(error.source.name), error)
    }
    catch (error: LinkageError) { quarantine(bundle, error); throw IOException("Source update is incompatible; retry after restart", error) }
    catch (error: Error) { noteFatal(bundle, error); throw error }

    private fun checkActive(bundle: Loaded) = synchronized(lock) {
        if (bundle !in active) throw IOException("Source update was disabled; restart to restore fallback")
    }

    private fun noteFatal(bundle: Loaded, error: Throwable) = synchronized(lock) {
        if (fatalErrors.size >= 16) fatalErrors.clear()
        fatalErrors[error] = bundle
    }
    fun recordFatal(error: Throwable) {
        val bundle = synchronized(lock) {
            var cause: Throwable? = error
            var remaining = 8
            while (cause != null && remaining-- > 0) {
                fatalErrors[cause]?.let { return@synchronized it }
                cause = cause.cause
            }
            null
        }
        if (bundle != null) fatal?.invoke(bundle)
    }
}
