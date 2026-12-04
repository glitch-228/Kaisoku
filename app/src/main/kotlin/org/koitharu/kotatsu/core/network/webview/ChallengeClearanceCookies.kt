package org.koitharu.kotatsu.core.network.webview

/** Auth cookies only: the Anubis cookie-verification and original-referer cookies grant no access. */
internal fun isChallengeClearanceCookie(name: String): Boolean =
    org.koitharu.kotatsu.core.parser.updates.ProtectionRuntime.isClearanceCookie(name)
