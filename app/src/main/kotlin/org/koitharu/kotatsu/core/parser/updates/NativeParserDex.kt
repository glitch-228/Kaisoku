package org.koitharu.kotatsu.core.parser.updates

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Definition ownership check, not a sandbox: the explicitly trusted publisher supplies executable code. */
internal object NativeParserDex {
    const val FACTORY = "org.koitharu.kotatsu.parsers.MangaParserFactoryKt"
    private const val PREFIX = "org.koitharu.kotatsu.parsers."

    fun owns(name: String): Boolean = name == FACTORY || name.startsWith(FACTORY + "$" ) ||
        name.startsWith(PREFIX + "site.") || name.startsWith(PREFIX + "core.") ||
        (name.startsWith(PREFIX + "util.") && !name.startsWith(PREFIX + "util.LinkResolver"))

    const val SOURCE_MODULE = PREFIX + "modules.impl.NativeSourceModuleV2"
    const val PROTECTION_MODULE = PREFIX + "modules.impl.BundledProtectionModuleV2"
    private val privateApi = listOf("MangaParser", "MangaLoaderContext", "MangaParserAuthProvider",
        "model.MangaParserSource", "util.LinkResolver")

    fun entryPoint(format: Int, kind: String): String = when {
        format == 1 -> FACTORY
        kind == "sources" -> SOURCE_MODULE
        kind == "protection" -> PROTECTION_MODULE
        else -> error("Unknown module role")
    }

    fun owns(name: String, format: Int, kind: String): Boolean = when {
        format == 1 -> owns(name)
        kind == "protection" -> name == PROTECTION_MODULE || name.startsWith(PROTECTION_MODULE + "$" )
        kind == "sources" -> name.startsWith("org.koitharu.kotatsu.site.") ||
            name == "org.koitharu.kotatsu.core.parser.CSSBackground" || name.startsWith("org.koitharu.kotatsu.core.parser.CSSBackground$") ||
            owns(name) || privateApi.any { name == PREFIX + it || name.startsWith(PREFIX + it + "$" ) } ||
            name == SOURCE_MODULE || name.startsWith(SOURCE_MODULE + "$" ) || name.startsWith(PREFIX + "modules.impl.novel.")
        else -> false
    }

    fun check(bytes: ByteArray, format: Int = 1, kind: String = "sources"): Set<String> {
        try {
            require(bytes.size >= 112 && bytes.size <= NativeParserManifest.MAX_DEX_BYTES)
            require(String(bytes, 0, 4, Charsets.US_ASCII) == "dex\n") { "Parser file is not dex code" }
            require(String(bytes, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040") && bytes[7] == 0.toByte())
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(data.getInt(32) == bytes.size && data.getInt(36) == 112 && data.getInt(40) == 0x12345678)
            fun table(countOffset: Int, entrySize: Int): Pair<Int, Int> {
                val count = data.getInt(countOffset)
                val offset = data.getInt(countOffset + 4)
                require(count in 1..200_000 && offset >= 112 && offset.toLong() + count.toLong() * entrySize <= bytes.size)
                return count to offset
            }
            val (strings, stringOffset) = table(56, 4)
            val (types, typeOffset) = table(64, 4)
            val (classes, classOffset) = table(96, 32)
            require(classes <= 100_000)
            val result = HashSet<String>()
            repeat(classes) { index ->
                val type = data.getInt(classOffset + index * 32)
                require(type in 0 until types)
                val string = data.getInt(typeOffset + type * 4)
                require(string in 0 until strings)
                var start = data.getInt(stringOffset + string * 4)
                require(start in 112 until bytes.size)
                var lengthBytes = 0
                while (true) {
                    require(start < bytes.size && ++lengthBytes <= 5)
                    if (bytes[start++].toInt() and 128 == 0) break
                }
                var end = start
                while (end < bytes.size && bytes[end] != 0.toByte()) {
                    require(end - start < 1024)
                    end++
                }
                require(end < bytes.size)
                val descriptor = String(bytes, start, end - start, Charsets.UTF_8)
                require(descriptor.startsWith("L") && descriptor.endsWith(";"))
                val name = descriptor.substring(1, descriptor.length - 1).replace('/', '.')
                require(owns(name, format, kind) && result.add(name)) { "Parser bundle defines a repeated or host-owned class: $name" }
            }
            return result
        } catch (error: Exception) {
            throw IOException(error.message ?: "Invalid native parser dex structure", error)
        }
    }
}
