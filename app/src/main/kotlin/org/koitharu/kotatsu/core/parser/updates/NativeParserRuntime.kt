package org.koitharu.kotatsu.core.parser.updates

import dalvik.system.PathClassLoader
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/** Process-scoped implementations. Installation cannot switch an in-flight chapter/image request. */
internal object NativeParserRuntime {
    internal class Loaded(
        val repository: NativeParserRepository,
        val manifest: NativeParserManifest,
        val files: List<File>,
        parent: ClassLoader,
        load: (String, ClassLoader) -> ClassLoader = { path, host -> ParserClassLoader(path, host) },
    ) {
        init { synchronized(lock) { mappedDirectories.addAll(files.map { it.parentFile.canonicalPath }) } }
        private val loader = load(files.joinToString(File.pathSeparator) { it.absolutePath }, parent)
        private val factory = loader.loadClass(NativeParserDex.FACTORY)
            .also { require(it.classLoader === loader) { "Downloaded parser factory resolved to built-in code" } }
            .getMethod("newParser", MangaParserSource::class.java, MangaLoaderContext::class.java)
        private val parsers = ConcurrentHashMap<String, MangaParser>()

        fun create(source: MangaParserSource, context: MangaLoaderContext): MangaParser = parsers.computeIfAbsent(source.name) {
            val result = try {
                factory.invoke(null, source, context) as MangaParser
            } catch (error: InvocationTargetException) { throw error.targetException }
            check(result.source == source) { "Downloaded parser returned a different source identity" }
            result
        }
    }

    private class ParserClassLoader(path: String, parent: ClassLoader) : PathClassLoader(path, parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(this) {
            if (NativeParserDex.owns(name)) {
                val type = findLoadedClass(name) ?: findClass(name)
                if (resolve) resolveClass(type)
                type
            } else super.loadClass(name, resolve)
        }
    }

    private val lock = Any()
    private var selected = emptyMap<String, Loaded>()
    private var frozen = false
    private var onReject: ((Loaded, Throwable) -> Unit)? = null
    private var onFatal: ((Loaded) -> Unit)? = null
    private val fatalErrors = IdentityHashMap<Throwable, Loaded>()
    private val mappedDirectories = HashSet<String>()

    fun isMapped(directory: File): Boolean = synchronized(lock) { directory.canonicalPath in mappedDirectories }

    /** Called on IO during startup, before the first native parser is requested. Never waits in the UI. */
    fun activate(bundles: List<Loaded>, reject: (Loaded, Throwable) -> Unit, fatal: (Loaded) -> Unit): Boolean = synchronized(lock) {
        if (frozen) return false
        val chosen = LinkedHashMap<String, Loaded>()
        for (bundle in bundles) for (source in bundle.manifest.sources) chosen.putIfAbsent(source, bundle)
        selected = chosen
        onReject = reject
        onFatal = fatal
        frozen = true
        true
    }

    fun wrap(source: MangaParserSource, context: MangaLoaderContext, builtIn: () -> MangaParser): MangaParser {
        val hasUpdate = synchronized(lock) { frozen = true; source.name in selected }
        if (!hasUpdate) return builtIn()
        return LiveNativeParser(source, context, builtIn)
    }

    fun selected(source: String): Loaded? = synchronized(lock) { selected[source] }

    fun quarantine(bundle: Loaded, error: Throwable) {
        val callback = synchronized(lock) {
            if (selected.values.none { it === bundle }) return
            selected = selected.filterValues { it !== bundle }
            onReject
        }
        callback?.invoke(bundle, error)
    }

    fun noteFatal(bundle: Loaded?, error: Throwable) = synchronized(lock) {
        if (bundle != null) {
            if (fatalErrors.size >= 16) fatalErrors.clear()
            fatalErrors[error] = bundle
        }
    }

    /** Crash handler only: an error actually crossing a downloaded call is attributed, not a matching class name. */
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
        if (bundle != null) onFatal?.invoke(bundle)
    }
}
