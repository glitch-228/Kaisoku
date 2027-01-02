package org.koitharu.kotatsu.backups.data

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.net.Proxy

class ProxyBackupSettingsTest {
    private val current = route("HTTP", "local.example", "3128") + mapOf(
        AppSettings.KEY_PROXY_LOGIN to "local-user", AppSettings.KEY_PROXY_PASSWORD to "local-secret",
        AppSettings.KEY_PROXY_BYPASS_ENABLED to true, AppSettings.KEY_PROXY_AUTH_PENDING to true,
        "theme" to "light", "keep_false" to false)

    @Test fun uncheckedRestorePreservesTheWholeLocalRouteForMergeAndReplace() {
        val incoming = route("DIRECT", "", "") + mapOf(
            AppSettings.KEY_PROXY_LOGIN to "foreign-user", AppSettings.KEY_PROXY_PASSWORD to "foreign-secret", "theme" to "dark")
        for (merge in listOf(false, true)) {
            val restored = ProxyBackupSettings.restore(current, incoming, false)
            val result = (if (merge) current else emptyMap()) + restored
            assertEquals(current.filterKeys { it in ProxyBackupSettings.keys }, result.filterKeys { it in ProxyBackupSettings.keys })
            assertEquals("dark", result["theme"])
            assertFalse(result.values.contains("foreign-secret"))
        }
    }

    @Test fun invalidForeignProxyDoesNotDamageDefaultOrDriveRestoration() {
        val incoming = route("INVALID", "https://bad.example/path", "not-a-port") + ("theme" to "dark")
        val result = ProxyBackupSettings.restore(current, incoming, false)
        assertEquals("local.example", result[AppSettings.KEY_PROXY_ADDRESS])
        assertEquals("local-secret", result[AppSettings.KEY_PROXY_PASSWORD])
        assertEquals("dark", result["theme"])
    }

    @Test fun explicitNewRouteNeverReusesOldOrIncomingCredentials() {
        val incoming = route("SOCKS", "remote.example", "1080") + mapOf(
            AppSettings.KEY_PROXY_LOGIN to "foreign-user", AppSettings.KEY_PROXY_PASSWORD to "foreign-secret")
        ProxyBackupSettings.validateIncoming(incoming)
        val result = ProxyBackupSettings.restore(current, incoming, true)
        assertEquals("SOCKS", result[AppSettings.KEY_PROXY_TYPE])
        assertEquals("remote.example", result[AppSettings.KEY_PROXY_ADDRESS])
        assertEquals("1080", result[AppSettings.KEY_PROXY_PORT])
        assertEquals("", result[AppSettings.KEY_PROXY_LOGIN])
        assertEquals("", result[AppSettings.KEY_PROXY_PASSWORD])
        assertEquals(true, result[AppSettings.KEY_PROXY_AUTH_PENDING])
        assertEquals(false, result[AppSettings.KEY_PROXY_BYPASS_ENABLED])
        assertEquals(result, ProxyBackupSettings.restore(result, incoming, true))
    }

    @Test fun exportOmitsSecretsButPreservesThePendingAuthenticationWitness() {
        val exported = ProxyBackupSettings.export(current)
        assertFalse(exported.containsKey(AppSettings.KEY_PROXY_LOGIN))
        assertFalse(exported.containsKey(AppSettings.KEY_PROXY_PASSWORD))
        assertEquals(true, exported[AppSettings.KEY_PROXY_AUTH_PENDING])
        val restored = ProxyBackupSettings.restore(current, exported, true)
        assertEquals(true, restored[AppSettings.KEY_PROXY_AUTH_PENDING])
        assertEquals(true, ProxyBackupSettings.export(restored)[AppSettings.KEY_PROXY_AUTH_PENDING])
    }

    @Test fun sourceDirectRequiresExplicitConsentAndClearsAuthentication() {
        val incoming = route("DIRECT", "unused", "invalid")
        assertEquals("HTTP", ProxyBackupSettings.restore(current, incoming, false)[AppSettings.KEY_PROXY_TYPE])
        val explicit = ProxyBackupSettings.restore(current, incoming, true)
        assertEquals("DIRECT", explicit[AppSettings.KEY_PROXY_TYPE])
        assertEquals("", explicit[AppSettings.KEY_PROXY_LOGIN])
        assertEquals("", explicit[AppSettings.KEY_PROXY_PASSWORD])
        assertEquals(false, explicit[AppSettings.KEY_PROXY_AUTH_PENDING])
    }

    @Test fun oldBackupsWithoutADeclaredRouteKeepTheCurrentProxy() {
        val incoming = mapOf("theme" to "dark", AppSettings.KEY_PROXY_ADDRESS to "not-a-route")
        assertEquals("local.example", ProxyBackupSettings.restore(current, incoming, true)[AppSettings.KEY_PROXY_ADDRESS])
        assertEquals("DIRECT", ProxyBackupSettings.export(emptyMap<String, Any>())[AppSettings.KEY_PROXY_TYPE])
    }

    @Test fun invalidOptInRoutesFailBeforeAnyInputMutation() {
        val bad = listOf(route("NOPE", "remote.example", "80"), route("HTTP", "", "80"),
            route("HTTP", "remote.example", "0"), route("HTTP", "remote.example", "65536"),
            route("HTTP", "https://remote.example/path", "80"), route("HTTP", "user@remote.example", "80"))
        for (incoming in bad) {
            val snapshot = incoming.toMap()
            assertThrows(InvalidProxyBackupSettingsException::class.java) { ProxyBackupSettings.validateIncoming(incoming) }
            assertThrows(InvalidProxyBackupSettingsException::class.java) { ProxyBackupSettings.restore(current, incoming, true) }
            assertEquals(snapshot, incoming)
            assertEquals("local-secret", current[AppSettings.KEY_PROXY_PASSWORD])
        }
    }

    @Test fun genericPreservedKeysSurviveFullReplacementIncludingFalseValues() {
        val result = ProxyBackupSettings.restore(current, mapOf("theme" to "dark", "keep_false" to true), false,
            setOf("theme", "keep_false"))
        assertEquals("light", result["theme"])
        assertEquals(false, result["keep_false"])
    }

    @Test fun localFilterPrototypeKeysAreNotPortable() {
        val key = "local_quick_filters.favorites.42"
        assertTrue(SensitiveBackupKeys.isSensitive(key))
        assertFalse(ProxyBackupSettings.export(current + (key to setOf("category:42"))).containsKey(key))
        assertFalse(ProxyBackupSettings.restore(current, mapOf(key to setOf("category:1")), false).containsKey(key))
    }

    @Test fun bypassDoesNotClearAPendingAuthenticationNotice() {
        assertFalse(ProxyBackupSettings.authResolvedByChange(AppSettings.KEY_PROXY_BYPASS_ENABLED, Proxy.Type.HTTP, "user", "secret"))
        assertFalse(ProxyBackupSettings.authResolvedByChange(AppSettings.KEY_PROXY_LOGIN, Proxy.Type.HTTP, "user", ""))
        assertTrue(ProxyBackupSettings.authResolvedByChange(AppSettings.KEY_PROXY_PASSWORD, Proxy.Type.HTTP, "user", "secret"))
        assertTrue(ProxyBackupSettings.authResolvedByChange(AppSettings.KEY_PROXY_TYPE, Proxy.Type.DIRECT, null, null))
    }

    private fun route(type: String, host: String, port: String): Map<String, Any> = mapOf(
        AppSettings.KEY_PROXY_TYPE to type, AppSettings.KEY_PROXY_ADDRESS to host, AppSettings.KEY_PROXY_PORT to port)
}
