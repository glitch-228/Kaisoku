package org.koitharu.kotatsu.core.parser.updates

/** Only this APK-pinned publisher may supply shared protection policy. */
internal object OfficialSourceFeed {
    private const val ROOT = "https://raw.githubusercontent.com/glitch-228/kaisoku-parsers/source-updates/v2"
    private const val KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAu9dFrcjVWMu+2ayQ0ilGW9hqW39/h2o5+tY/9TYVmkYhZY3Lg8Y50r5QDyMFWmml56sPMwj3M1zAbeW6fQ0Vcf7eqwZl2HnYwABYufgfV/j/z8fujvS4pZY6mf4nFg6InbKWRxH2KmcC4ilECIkzixBJaLsfFmNhcvAhD64m+aeQ6/T7RjRc6AZBm2wCK701WB9V3Pv3pBZgfES5GkVRK0O9FFKhepbfjCCPowCjHLfFGEPQwg4fU1kKouFxsIqtaUlRbJJ0sfBcqVbuFElHqmehHzF3kSm5/1fk/8yc9r62jgPjkLgKR78RTQIsqnmm15z/BYdsgO9Gk5k3Bqd1TxTuOX8aCSEYAZBeoQARGdBbZ24YTJc0lJbLhXbAZpuOaeuR/J0GoBMaS0+qpaW2GXu3HBRLe6OeQeGnvnV8V5znREyg0VfE467k4EII73wC61a643iUCZTaz7by2rtLcx75HxcENRe44YbXUkatQz1Zvry0hguIX/QiwKzTLI17AgMBAAE="
    private const val FINGERPRINT = "55c06b88799597cc8e5b4543e0b53e4d699f0fdf41bee2f6177b9ed2e7222b3c"
    val sources = NativeParserRepository("kaisoku.sources.v2", "Kaisoku sources", "$ROOT/sources/repository.json",
        "$ROOT/sources/manifest.json", KEY, format = 2)
    val protection = NativeParserRepository("kaisoku.protection.v2", "Kaisoku source compatibility", "$ROOT/protection/repository.json",
        "$ROOT/protection/manifest.json", KEY, format = 2, kind = "protection")
    val repositories get() = listOf(sources, protection)
    fun requirePermitted(repository: NativeParserRepository) {
        if (repository.kind == "protection") require(repository.format == 2 &&
            repository.id == protection.id && repository.fingerprint == FINGERPRINT) {
            "Only the APK-pinned Kaisoku publisher can update shared protection policy"
        }
        if (repository.id == sources.id || repository.id == protection.id) require(repository.fingerprint == FINGERPRINT) {
            "Official source repository signing key changed"
        }
    }
}
