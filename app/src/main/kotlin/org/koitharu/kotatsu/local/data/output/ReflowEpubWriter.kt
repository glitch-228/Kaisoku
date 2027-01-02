package org.koitharu.kotatsu.local.data.output

import java.io.OutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Streaming EPUB 3 output. At most one page and its illustration are retained at a time. */
internal object ReflowEpubWriter {
    data class Asset(val name: String, val mediaType: String, val open: () -> InputStream)
    data class Page(val title: String, val html: String, val illustration: ByteArray? = null,
        val identity: String? = null, val assets: List<Asset> = emptyList())

    fun write(
        output: OutputStream,
        title: String,
        authors: Set<String>,
        pageCount: Int,
        checkCancelled: () -> Unit = {},
        identifier: String? = null,
        sourceIdentity: String? = null,
        page: (Int) -> Page,
    ) {
        require(title.length <= 16_384 && authors.size <= 100 && authors.all { it.length <= 4_096 }) {
            "Book metadata is too large"
        }
        require(pageCount in 1..5_000) { "Too many chapters to export" }
        require(identifier == null || identifier.length <= 16_384)
        require(sourceIdentity == null || sourceIdentity.length <= 16_384)
        ZipOutputStream(output).use { zip ->
            val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(mime) }.value
            })
            zip.write(mime)
            zip.closeEntry()
            zip.text("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent())
            val manifest = StringBuilder()
            val spine = StringBuilder()
            val navigation = StringBuilder()
            var totalTextBytes = 0L
            var totalAssetBytes = 0L
            var totalAssets = 0
            val assetNames = HashSet<String>()
            val identities = StringBuilder()
            val buffer = ByteArray(64 * 1024)
            for (index in 0 until pageCount) {
                checkCancelled()
                val value = page(index)
                val name = "page-$index"
                val htmlBytes = value.html.toByteArray(Charsets.UTF_8).size
                totalTextBytes += htmlBytes
                require(htmlBytes <= 4 * 1024 * 1024 && totalTextBytes <= 100L * 1024 * 1024) {
                    "PDF text exceeds EPUB reading limits"
                }
                require(value.assets.size <= 1_000 && value.title.length <= 16_384 &&
                    (value.identity == null || value.identity.length <= 16_384)) { "Chapter metadata is too large" }
                value.identity?.let { identities.append("<dc:identifier id=\"chapter-$index-identity\">${escape(it)}</dc:identifier>") }
                for ((assetIndex, asset) in value.assets.withIndex()) {
                    checkCancelled()
                    require(++totalAssets + pageCount + 4 <= 20_000 && asset.name.matches(Regex("image-[0-9]+-[0-9]+\\.[a-z0-9]+")) &&
                        assetNames.add(asset.name) && asset.mediaType in setOf("image/jpeg", "image/png", "image/gif", "image/webp")) {
                        "Invalid or excessive EPUB illustrations"
                    }
                    zip.putNextEntry(ZipEntry("OEBPS/${asset.name}"))
                    var size = 0L
                    asset.open().use { input ->
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            totalAssetBytes += count
                            require(size <= 16L * 1024 * 1024 && totalAssetBytes <= 1024L * 1024 * 1024) {
                                "EPUB illustrations exceed the export size limit"
                            }
                            zip.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                    manifest.append("<item id=\"asset-$index-$assetIndex\" href=\"${asset.name}\" media-type=\"${asset.mediaType}\"/>")
                }
                val picture = value.illustration?.let { bytes ->
                    require(bytes.size <= 16 * 1024 * 1024) { "PDF illustration is too large" }
                    zip.putNextEntry(ZipEntry("OEBPS/$name.jpg"))
                    zip.write(bytes)
                    zip.closeEntry()
                    manifest.append("<item id=\"image-$index\" href=\"$name.jpg\" media-type=\"image/jpeg\"/>")
                    "<p><img src=\"$name.jpg\" alt=\"${escape(value.title)}\"/></p>"
                }.orEmpty()
                val chapterDocument = """<?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml"><head><title>${escape(value.title)}</title>
                    <style>body{line-height:1.5}img{max-width:100%;height:auto}p{margin:0 0 1em}</style>
                    </head><body><h2>${escape(value.title)}</h2>${value.html}$picture</body></html>""".trimIndent()
                val documentBytes = chapterDocument.toByteArray(Charsets.UTF_8).size
                totalTextBytes += documentBytes - htmlBytes
                require(documentBytes <= 4 * 1024 * 1024 && totalTextBytes <= 100L * 1024 * 1024) { "EPUB chapter text exceeds reading limits" }
                zip.text("OEBPS/$name.xhtml", chapterDocument)
                manifest.append("<item id=\"$name\" href=\"$name.xhtml\" media-type=\"application/xhtml+xml\"/>")
                spine.append("<itemref idref=\"$name\"/>")
                navigation.append("<li><a href=\"$name.xhtml\">${escape(value.title)}</a></li>")
                require(navigation.length <= 2 * 1024 * 1024 &&
                    manifest.length.toLong() + spine.length + identities.length <= 2 * 1024 * 1024) {
                    "EPUB package metadata exceeds reading limits"
                }
            }
            checkCancelled()
            val navDocument = """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>${escape(title)}</title></head><body><nav epub:type="toc" id="toc">
                <ol>$navigation</ol></nav></body></html>""".trimIndent()
            require(navDocument.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) { "EPUB navigation exceeds reading limits" }
            zip.text("OEBPS/nav.xhtml", navDocument)
            val creators = authors.joinToString("") { "<dc:creator>${escape(it)}</dc:creator>" }
            val packageDocument = """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="book-id">${escape(identifier ?: "urn:uuid:${UUID.randomUUID()}")}</dc:identifier>
                ${sourceIdentity?.let { "<dc:source>${escape(it)}</dc:source>" }.orEmpty()}$identities
                <dc:title>${escape(title)}</dc:title>$creators<dc:language>und</dc:language>
                <meta property="dcterms:modified">${java.time.Instant.now().toString().substringBefore('.')
                    .substringBefore('Z')}Z</meta></metadata><manifest>$manifest
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                </manifest><spine>$spine</spine></package>""".trimIndent()
            require(packageDocument.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) { "EPUB metadata exceeds reading limits" }
            zip.text("OEBPS/package.opf", packageDocument)
        }
    }

    private fun ZipOutputStream.text(path: String, value: String) {
        putNextEntry(ZipEntry(path))
        write(value.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    fun escape(value: String): String = buildString(value.length) {
        value.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (c >= ' ' || c == '\n' || c == '\r' || c == '\t') append(c)
            }
        }
    }
}

/** Preserve explicit paragraphs; only join a word split at a PDF line break. */
internal fun reflowPdfText(text: String): String = text.replace("\r\n", "\n")
    .split(Regex("\\n\\s*\\n"))
    .map { block ->
        block.replace(Regex("([\\p{L}])-\\n(?=[\\p{Ll}])"), "$1")
            .lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
    }.filter(String::isNotBlank)
    .joinToString("") { "<p>${ReflowEpubWriter.escape(it)}</p>" }
