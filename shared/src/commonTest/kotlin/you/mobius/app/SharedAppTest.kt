package you.mobius.app

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAppTest {
    @AfterTest
    fun forget() = SharedApp.done()

    @Test
    fun sharedListingReadsStoreLinksOfThisMobiusYouOnly() {
        assertEquals("community:app_49ad11", sharedListing("https://www.mobius.you/store/community:app_49ad11"))
        assertEquals("community:app_49ad11", sharedListing("https://www.mobius.you/store/community%3Aapp_49ad11"))
        assertEquals("pages", sharedListing("https://www.mobius.you/store/Pages?utm=1#top"))
        assertEquals("pages", sharedListing("https://staging.mobius.you/store/pages", MobiusEnvironment.Staging))
        listOf(
            "https://staging.mobius.you/store/pages",
            "http://www.mobius.you/store/pages",
            "https://www.mobius.you.evil.example/store/pages",
            "https://www.mobius.you/web/store/pages",
            "https://www.mobius.you/store/",
            "https://www.mobius.you/store/pages/more",
            "https://www.mobius.you/store/other:app_1",
            "https://www.mobius.you/store/a%26app%3D2",
            "https://www.mobius.you/store/" + "a".repeat(101),
            "you.mobius.app://auth/callback?code=c",
            "nonsense",
        ).forEach { assertNull(sharedListing(it), it) }
    }

    @Test
    fun storePageIsTheListingInTheWorkspacesAppStore() {
        val page = "https://sam.example/shell/?app=store&intent=app%3Acommunity%3Aapp_1"
        assertEquals(page, storePage("https://sam.example/", "community:app_1"))
        assertEquals(page, storePage("https://sam.example", "community:app_1"))
    }

    @Test
    fun setupPageIsNotALinkTheAppOpensItself() {
        val page = sharedAppSetupPage("pages")
        assertEquals("https://www.mobius.you/web/store/pages", page)
        assertNull(sharedListing(page))
    }

    @Test
    fun aSharedAppWaitsUntilItIsDone() {
        SharedApp.open("https://www.mobius.you/store/pages")
        SharedApp.open("https://www.mobius.you/dashboard")
        assertEquals("pages", SharedApp.link.value?.listing)
        SharedApp.done()
        assertNull(SharedApp.link.value)
    }

    @Test
    fun theSameLinkTappedAgainIsANewOne() {
        SharedApp.open("https://www.mobius.you/store/pages")
        val first = SharedApp.link.value
        SharedApp.open("https://www.mobius.you/store/pages")
        assertNotEquals(first, SharedApp.link.value)
    }

    @Test
    fun aSharedAppOpensOnlyInARunningWorkspaceOfTheUsersOwn() {
        assertTrue(Workspace("a", "Mine", "https://a.example").canOpenSharedApp)
        assertTrue(Workspace("b", "Linked", "https://b.example", kind = "linked").canOpenSharedApp)
        assertFalse(Workspace("c", "Theirs", "https://c.example", kind = "shared").canOpenSharedApp)
        assertFalse(Workspace("d", "New", "https://d.example", "starting").canOpenSharedApp)
    }

    @Test
    fun aWorkspaceSomeoneSharedIsNotTheUsersOwn() {
        assertTrue(Workspace("a", "Mine", "https://a.example").isOwn)
        assertTrue(Workspace("b", "Linked", "https://b.example", kind = "linked").isOwn)
        assertFalse(Workspace("c", "Theirs", "https://c.example", kind = "shared").isOwn)
    }
}
