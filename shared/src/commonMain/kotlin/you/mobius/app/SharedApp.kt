package you.mobius.app

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What mobius.you accepts as a listing: `community:<app id>`, or one of Möbius's own apps. */
private val ListingRegex = Regex("(?:community:)?[a-z0-9][a-z0-9_-]{0,99}")

/**
 * The App Store app someone shared with the user, as a mobius.you link (`/store/<listing>`) that the
 * phone opened in this app. It waits here until one of the user's workspaces opens its App Store page.
 */
object SharedApp {
    private val _link = MutableStateFlow<SharedAppLink?>(null)
    val link: StateFlow<SharedAppLink?> = _link.asStateFlow()

    /** Called by the app layers with every web address the phone opens in the app. */
    fun open(url: String) {
        sharedListing(url)?.let { _link.value = SharedAppLink(it) }
    }

    /** A workspace or the browser has it now, or the user went on without it. */
    internal fun done() {
        _link.value = null
    }
}

/** One tap on a shared link. Two taps on the same link differ, so the second is answered too. */
class SharedAppLink(val listing: String)

/** Whether a shared app can open here: only its owner installs apps in a workspace, and it has to be up. */
internal val Workspace.canOpenSharedApp: Boolean get() = isOwn && status == STATUS_RUNNING

/** The listing a shared link of [environment]'s mobius.you names, or null for any other address. */
internal fun sharedListing(url: String, environment: MobiusEnvironment = MobiusEnvironment.current): String? {
    if (originOf(url) != originOf(environment.baseUrl)) return null
    val path = runCatching { Url(url).segments }.getOrNull() ?: return null
    if (path.size != 2 || path[0] != "store") return null
    return path[1].lowercase().takeIf(ListingRegex::matches)
}

/** [listing]'s App Store page in [workspace]. */
internal fun storePage(workspace: String, listing: String): String =
    URLBuilder(originOf(workspace) ?: workspace).apply {
        appendPathSegments("shell", "")
        parameters.append("app", "store")
        parameters.append("intent", "app:$listing")
    }.buildString()

/**
 * The page that sets up a Möbius for [listing], for a user without one. The same as the shared link's,
 * at an address the phone doesn't open in this app again.
 */
internal fun sharedAppSetupPage(listing: String, environment: MobiusEnvironment = MobiusEnvironment.current): String =
    "${environment.baseUrl}/web/store/$listing"
