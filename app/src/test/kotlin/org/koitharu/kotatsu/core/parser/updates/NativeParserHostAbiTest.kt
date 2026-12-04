package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.lang.reflect.Modifier

class NativeParserHostAbiTest {
    @Test fun nativeUpdatesRetainBothExistingPluginDefaultMethodContracts() {
        val getter = MangaParser::class.java.getMethod("getAuthorizationProvider")
        assertTrue("Existing JVM-default clients must keep their inherited method", getter.isDefault)
        val legacy = Class.forName("org.koitharu.kotatsu.parsers.MangaParser\$DefaultImpls")
            .getMethod("getAuthorizationProvider", MangaParser::class.java)
        assertTrue("Older Kotlin clients still call the static compatibility bridge", Modifier.isStatic(legacy.modifiers))
        for (argument in listOf(MangaParserSource::class.java, MangaSource::class.java)) {
            val method = MangaLoaderContext::class.java.getMethod("newParserInstance", argument)
            assertEquals(MangaParser::class.java, method.returnType)
            assertFalse(Modifier.isFinal(method.modifiers))
        }
    }
}
