package org.koitharu.kotatsu.core.network.webview.adblock

import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

/** A deliberately bounded subset of uBOL's declarative data, never downloaded scripts or redirects. */
internal class UbolRules private constructor(
    private val byDomain: Map<String, List<RequestRule>>,
    private val generic: List<RequestRule>,
    private val cosmetics: Cosmetics,
    val ruleCount: Int,
) {
    fun shouldLoad(url: HttpUrl, page: HttpUrl?, method: String?, type: String?): Boolean {
        if (url.toString().length > 8192 || page == null) return true
        val normalizedMethod = method?.lowercase()
        val thirdParty = page?.let { (url.topPrivateDomain() ?: url.host) != (it.topPrivateDomain() ?: it.host) }
        var best: RequestRule? = null
        var inspected = 0
        for (domain in parents(url.host) + "") {
            val candidates = if (domain.isEmpty()) generic else byDomain[domain].orEmpty()
            for (rule in candidates) {
                if (++inspected > 2048) return true
                if (rule.matches(url, page, normalizedMethod, type, thirdParty)) {
                    val previous = best
                    if (previous == null || rule.priority > previous.priority ||
                        (rule.priority == previous.priority && rule.allow)) best = rule
                }
            }
        }
        return best?.allow != false
    }

    fun cosmeticScript(host: String): String? {
        val css = cosmetics.css(host) ?: return null
        return "(function(){var s=document.getElementById('kaisoku-adblock');if(!s){s=document.createElement('style');" +
            "s.id='kaisoku-adblock';(document.head||document.documentElement).appendChild(s);}s.textContent=" +
            JSONObject.quote(css) + ";})();"
    }

    private data class RequestRule(
        val allow: Boolean,
        val priority: Int,
        val excludedDomains: List<String>,
        val initiators: List<String>,
        val excludedInitiators: List<String>,
        val thirdParty: Boolean?,
        val types: List<String>,
        val excludedTypes: List<String>,
        val methods: List<String>,
        val excludedMethods: List<String>,
        val pattern: UrlPattern?,
    ) {
        fun matches(url: HttpUrl, page: HttpUrl?, method: String?, type: String?, requestThirdParty: Boolean?): Boolean {
            if (excludedDomains.any { matchesHost(url.host, it) }) return false
            if (initiators.isNotEmpty() && (page == null || initiators.none { matchesHost(page.host, it) })) return false
            if (page != null && excludedInitiators.any { matchesHost(page.host, it) }) return false
            if (thirdParty != null) {
                if (requestThirdParty == null && !allow) return false
                if (requestThirdParty != null && requestThirdParty != thirdParty) return false
            }
            if (!metadataMatches(type, types, excludedTypes) || !metadataMatches(method, methods, excludedMethods)) return false
            return pattern?.matches(url, allow) ?: true
        }

        private fun metadataMatches(actual: String?, included: List<String>, excluded: List<String>): Boolean =
            if (actual == null) allow || included.isEmpty() && excluded.isEmpty()
            else (included.isEmpty() || actual in included) && actual !in excluded
    }

    private data class UrlPattern(val raw: String, val domain: String?, val supported: Boolean) {
        private val necessaryLiteral = if (supported) "" else raw.split('*', '^', '|').maxByOrNull { it.length }.orEmpty()
        private val tail = domain?.let { raw.substring(2 + it.length).removePrefix("^").removeSuffix("*") }
        private val filter = raw.removePrefix("|").removeSuffix("|").removeSuffix("*")
        fun matches(url: HttpUrl, allow: Boolean): Boolean {
            val value = url.toString()
            if (!supported) {
                // Only used for exceptions: a necessary literal is a safe over-approximation.
                return allow && value.contains(necessaryLiteral, ignoreCase = true)
            }
            if (domain != null) {
                if (!matchesHost(url.host, domain)) return false
                return tail.isNullOrEmpty() || (url.encodedPath + if (url.encodedQuery == null) "" else "?${url.encodedQuery}")
                    .startsWith(tail, ignoreCase = true)
            }
            return when {
                raw.startsWith('|') && raw.endsWith('|') -> value.equals(filter, ignoreCase = true)
                raw.startsWith('|') -> value.startsWith(filter, ignoreCase = true)
                raw.endsWith('|') -> value.endsWith(filter, ignoreCase = true)
                else -> value.contains(filter, ignoreCase = true)
            }
        }

        companion object {
            fun parse(value: String): UrlPattern? {
                if (value.isEmpty()) return null
                if (value.length > 512) return UrlPattern(value.take(512), null, false)
                val domain = value.takeIf { it.startsWith("||") }?.substring(2)
                    ?.takeWhile { it.isLetterOrDigit() || it == '.' || it == '-' }?.takeIf { it.contains('.') }
                val tail = if (domain == null) value else value.substring(2 + domain.length).removePrefix("^")
                val supported = if (domain != null) {
                    val originalTail = value.substring(2 + domain.length)
                    (!originalTail.startsWith('^') || originalTail == "^") &&
                        (tail.isEmpty() || tail.startsWith('/')) && !tail.removeSuffix("*").any { it in "*^|" }
                } else !value.removePrefix("|").removeSuffix("|").removeSuffix("*").any { it in "*^|" }
                return UrlPattern(value, domain, supported)
            }
        }
    }

    private class Cosmetics(private val selectors: List<String>, private val lists: List<List<Int>>,
                            private val hostLists: Map<String, Int>) {
        fun css(host: String): String? {
            val selected = LinkedHashSet<String>()
            val exceptions = HashSet<String>()
            var inspected = 0
            for (candidate in parents(host)) {
                val list = hostLists[candidate]?.let { lists.getOrNull(it) }.orEmpty()
                for (ref in list) {
                    if (++inspected > 512) return null
                    val selector = selectors.getOrNull(if (ref >= 0) ref else ref.inv()) ?: continue
                    if (ref >= 0) selected += selector else exceptions += selector
                }
            }
            return selected.asSequence().filter { it !in exceptions && safeSelector(it) }.take(64)
                .joinToString(",").takeIf { it.isNotEmpty() }?.let { "$it{display:none!important}" }
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val REMOVE_COSMETICS = "(function(){var s=document.getElementById('kaisoku-adblock');if(s&&s.parentNode)s.parentNode.removeChild(s);})();"
        private val conditionKeys = setOf("urlFilter", "requestDomains", "excludedRequestDomains", "initiatorDomains",
            "excludedInitiatorDomains", "domainType", "resourceTypes", "excludedResourceTypes", "requestMethods", "excludedRequestMethods")

        fun parse(requests: String, cosmetics: String): UbolRules {
            require(requests.length <= MAX_FILE_BYTES && cosmetics.length <= MAX_FILE_BYTES)
            val json = JSONArray(requests)
            require(json.length() in 1..10000)
            val index = HashMap<String, MutableList<RequestRule>>()
            val generic = ArrayList<RequestRule>()
            var count = 0
            var aliases = 0
            for (i in 0 until json.length()) {
                val item = json.optJSONObject(i) ?: continue
                val action = item.optJSONObject("action")?.optString("type")
                if (action != "block" && action != "allow") continue
                val allow = action == "allow"
                val c = item.optJSONObject("condition") ?: continue
                require(conditionKeys.filterNot { it in setOf("urlFilter", "domainType") }
                    .none { c.has(it) && c.opt(it) !is JSONArray }) { "Malformed rule condition" }
                val unsupported = c.keys().asSequence().any { it !in conditionKeys }
                if (unsupported && !allow) continue
                val pattern = UrlPattern.parse(c.optString("urlFilter"))
                if (pattern?.supported == false && !allow) continue
                val domains = c.strings("requestDomains")
                if (!allow && domains.isEmpty() && pattern == null) continue
                val domainType = c.optString("domainType")
                if (!allow && domainType.isNotEmpty() && domainType !in setOf("thirdParty", "firstParty")) continue
                val rule = RequestRule(allow, item.optInt("priority", 1).coerceIn(1, 1000000),
                    c.strings("excludedRequestDomains"), c.strings("initiatorDomains"), c.strings("excludedInitiatorDomains"),
                    when (domainType) { "thirdParty" -> true; "firstParty" -> false; else -> null },
                    c.strings("resourceTypes"), c.strings("excludedResourceTypes"),
                    c.strings("requestMethods"), c.strings("excludedRequestMethods"), pattern)
                val keys = domains.ifEmpty { listOfNotNull(pattern?.domain?.takeIf { pattern.supported }) }
                if (keys.isEmpty()) {
                    if (generic.count { !it.allow } >= 256 && !allow) continue
                    generic += rule
                } else {
                    aliases += keys.size
                    require(aliases <= 100000)
                    for (domain in keys) index.getOrPut(domain) { ArrayList() }.add(rule)
                }
                count++
            }
            require(count > 0)
            val cosmetic = JSONObject(cosmetics)
            val selectors = cosmetic.strings("selectors", 20000)
            val lists = cosmetic.strings("selectorLists", 20000).map { entry ->
                require(entry.length <= 32768)
                entry.split(',').mapNotNull { it.toIntOrNull() }.also { require(it.size <= 4096) }
            }
            val hosts = cosmetic.strings("hostnames", 20000)
            val refs = cosmetic.optJSONArray("selectorListRefs") ?: JSONArray()
            require(refs.length() == hosts.size)
            val hostLists = hosts.mapIndexedNotNull { i, host ->
                refs.optInt(i, -1).takeIf { it in lists.indices }?.let { host to it }
            }.toMap()
            return UbolRules(index, generic, Cosmetics(selectors, lists, hostLists), count)
        }

        private fun JSONObject.strings(key: String, limit: Int = 100000): List<String> {
            val array = optJSONArray(key) ?: return emptyList()
            require(array.length() <= limit)
            return (0 until array.length()).map { array.getString(it) }
        }

        private fun parents(host: String): List<String> {
            val result = ArrayList<String>()
            var value = host
            while (value.isNotEmpty()) {
                result += value
                val dot = value.indexOf('.')
                if (dot < 0) break
                value = value.substring(dot + 1)
            }
            return result
        }

        private fun matchesHost(host: String, domain: String) = host == domain || host.endsWith(".$domain")

        private fun safeSelector(selector: String): Boolean {
            if (selector.length !in 1..256 || selector.trim() in setOf("html", "body", "*") ||
                selector.any { it in "{};@\\<" || it.code < 32 } ||
                listOf("captcha", "challenge", "turnstile").any { selector.contains(it, ignoreCase = true) }) return false
            var quote: Char? = null
            var attribute = false
            for (character in selector) {
                if (quote != null) {
                    if (character == quote) quote = null
                } else when (character) {
                    '\'', '"' -> { if (!attribute) return false; quote = character }
                    '[' -> { if (attribute) return false; attribute = true }
                    ']' -> { if (!attribute) return false; attribute = false }
                    '(', ')', '/', ':' -> return false
                }
            }
            return quote == null && !attribute
        }
    }
}
