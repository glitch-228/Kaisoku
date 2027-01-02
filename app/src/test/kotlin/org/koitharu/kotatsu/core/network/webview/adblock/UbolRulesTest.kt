package org.koitharu.kotatsu.core.network.webview.adblock

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import android.app.Application
import okhttp3.internal.platform.PlatformRegistry
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UbolRulesTest {
    private val page = "https://reader.example/title".toHttpUrl()

    @Before fun initializeAndroidPublicSuffixAssets() {
        PlatformRegistry.applicationContext = RuntimeEnvironment.getApplication()
    }

    @Test fun domainRulesIncludeSubdomainsButNotLookalikeHosts() {
        val rules = rules("""{"id":1,"action":{"type":"block"},"condition":{"requestDomains":["ads.example"]}}""")
        assertFalse(rules.shouldLoad("https://sub.ads.example/ad".toHttpUrl(), page, "GET", null))
        assertTrue(rules.shouldLoad("https://ads.example.evil/ad".toHttpUrl(), page, "GET", null))
    }

    @Test fun higherPriorityExceptionWinsWithoutBroadeningAResourceConstraint() {
        val rules = rules("""{"action":{"type":"block"},"priority":10,"condition":{"urlFilter":"||ads.example^"}},
            {"action":{"type":"allow"},"priority":30,"condition":{"urlFilter":"||ads.example/safe/"}}""")
        assertTrue(rules.shouldLoad("https://ads.example/safe/image".toHttpUrl(), page, "GET", "image"))
        assertFalse(rules.shouldLoad("https://ads.example/advert".toHttpUrl(), page, "GET", "image"))
    }

    @Test fun anEndAnchorDoesNotMatchTheMiddleOfAUrl() {
        val rules = rules("""{"action":{"type":"block"},"condition":{"urlFilter":"/advert.js|"}}""")
        assertFalse(rules.shouldLoad("https://cdn.example/advert.js".toHttpUrl(), page, "GET", "script"))
        assertTrue(rules.shouldLoad("https://cdn.example/advert.js?legitimate".toHttpUrl(), page, "GET", "script"))
    }

    @Test fun unknownMetadataCannotTurnATypeRuleIntoAnUnconditionalBlock() {
        val rules = rules("""{"action":{"type":"block"},"condition":{"urlFilter":"||ads.example^","resourceTypes":["script"]}}""")
        assertTrue(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), page, "GET", null))
        assertFalse(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), page, "GET", "script"))
        assertTrue(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), page, "GET", "image"))
    }

    @Test fun domainExclusionsAndFirstPartyConditionsAreRespected() {
        val rules = rules("""{"action":{"type":"block"},"condition":{"requestDomains":["ads.example"],
            "domainType":"thirdParty","excludedInitiatorDomains":["trusted.example"]}}""")
        assertFalse(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), page, "GET", null))
        assertTrue(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), "https://trusted.example".toHttpUrl(), "GET", null))
        assertTrue(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), "https://ads.example".toHttpUrl(), "GET", null))
        assertTrue(rules.shouldLoad("https://ads.example/ad".toHttpUrl(), null, "GET", null))
    }

    @Test fun unsupportedActionsAndConditionsAreNotSilentlyApproximatedAsBlocks() {
        val rules = rules("""{"action":{"type":"block"},"condition":{"requestDomains":["ads.example"]}},
            {"action":{"type":"redirect"},"condition":{"requestDomains":["images.example"]}},
            {"action":{"type":"block"},"condition":{"regexFilter":".*","requestDomains":["reader.example"]}}""")
        assertTrue(rules.shouldLoad("https://images.example/page".toHttpUrl(), page, "GET", "image"))
        assertTrue(rules.shouldLoad("https://reader.example/page".toHttpUrl(), page, "GET", "image"))
    }

    @Test fun uncertainExceptionKeepsItsNecessaryUrlLiteral() {
        val rules = rules("""{"action":{"type":"block"},"priority":10,"condition":{"requestDomains":["ads.example"]}},
            {"action":{"type":"allow"},"priority":30,"condition":{"urlFilter":"/safe*image^","resourceTypes":["image"]}}""")
        assertTrue(rules.shouldLoad("https://ads.example/safe-big-image".toHttpUrl(), page, "GET", null))
        assertFalse(rules.shouldLoad("https://ads.example/advert".toHttpUrl(), page, "GET", null))
    }

    @Test fun cosmeticsAreStaticDomainScopedAndExceptionsWin() {
        val css = """{"selectors":[".advert","#sponsor","body:has(.x)",".captcha","a[href^=\"https://advert.example/\"]"],"selectorLists":["0,1,2,3,4","-1"],
            "hostnames":["reader.example","safe.reader.example"],"selectorListRefs":[0,1]}"""
        val rules = rules("""{"action":{"type":"block"},"condition":{"requestDomains":["ads.example"]}}""", css)
        val script = checkNotNull(rules.cosmeticScript("reader.example"))
        assertTrue(script.contains(".advert,#sponsor"))
        assertFalse(script.contains("body:has"))
        assertFalse(script.contains(".captcha"))
        assertTrue(script.contains("advert.example"))
        assertNull(rules.cosmeticScript("elsewhere.example"))
        val safe = checkNotNull(rules.cosmeticScript("safe.reader.example"))
        assertFalse(safe.contains(".advert"))
        assertTrue(safe.contains("#sponsor"))
    }

    @Test fun malformedConditionsDoNotReplaceAValidCache() {
        assertThrows(IllegalArgumentException::class.java) {
            rules("""{"action":{"type":"block"},"condition":{"requestDomains":"wrong"}}""")
        }
        assertThrows(IllegalArgumentException::class.java) { UbolRules.parse("[]", "{}") }
    }

    private fun rules(entries: String, cosmetics: String = "{}") = UbolRules.parse("[$entries]", cosmetics)
}
