package you.mobius.app

import kotlin.test.Test
import kotlin.test.assertEquals

class ExternalLinksTest {
    @Test
    fun webPagesStayInTheWebView() {
        assertEquals(LinkHandling.InWebView, linkHandling("https://example.mobius.you/apps"))
        assertEquals(LinkHandling.InWebView, linkHandling("about:blank"))
        assertEquals(LinkHandling.InWebView, linkHandling("blob:https://example.mobius.you/1234"))
    }

    @Test
    fun theStagingAppBlocksProductionMobiusYou() {
        MobiusEnvironment.current = MobiusEnvironment.Staging
        try {
            assertEquals(LinkHandling.Blocked("https://www.mobius.you/"), linkHandling("https://www.mobius.you/"))
            assertEquals(LinkHandling.InWebView, linkHandling("https://staging.mobius.you/"))
        } finally {
            MobiusEnvironment.current = MobiusEnvironment.Production
        }
        assertEquals(LinkHandling.InWebView, linkHandling("https://www.mobius.you/"))
    }

    @Test
    fun otherAppLinksOpenOutside() {
        assertEquals(LinkHandling.Outside("mailto:hi@mobius.you"), linkHandling("mailto:hi@mobius.you"))
        assertEquals(LinkHandling.Outside("tel:+38761000000"), linkHandling("tel:+38761000000"))
        assertEquals(
            LinkHandling.Outside("itms-apps://apps.apple.com/app/id1"),
            linkHandling("itms-apps://apps.apple.com/app/id1"),
        )
    }

    @Test
    fun anIntentLinkOpensItsFallbackInSafari() {
        val link = "intent://example.mobius.you/apps/motion-lab?install=1#Intent;scheme=https;" +
            "S.browser_fallback_url=https%3A%2F%2Fexample.mobius.you%2Fapps%2Fmotion-lab%3Finstall%3D1;end"
        assertEquals(LinkHandling.Outside("https://example.mobius.you/apps/motion-lab?install=1"), linkHandling(link))
    }

    @Test
    fun anIntentLinkWithoutAWebFallbackIsDropped() {
        assertEquals(LinkHandling.Drop, linkHandling("intent://x#Intent;scheme=https;package=com.android.chrome;end"))
        assertEquals(
            LinkHandling.Drop,
            linkHandling("intent://x#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"),
        )
        assertEquals(LinkHandling.Drop, linkHandling("intent://x"))
    }
}
