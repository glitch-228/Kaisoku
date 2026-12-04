package org.koitharu.kotatsu.core.parser.updates

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.core.util.ext.redactSecrets

private val repositoryUrl = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

/** Signed hosting links may use arbitrary credential parameter names; omit every URL query in reports. */
internal fun String.nativeParserDiagnostic(): String = take(64 * 1024).replace(repositoryUrl) { match ->
    match.value.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.query(null)?.fragment(null)
        ?.build()?.toString() ?: "[repository URL]"
}.redactSecrets().take(32 * 1024)
