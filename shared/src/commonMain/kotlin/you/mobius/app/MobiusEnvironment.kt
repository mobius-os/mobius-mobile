package you.mobius.app

import io.ktor.http.Url

/**
 * The mobius.you the app talks to: [Production], or [Staging] in the staging build of the app, which
 * has its own app ID so both can be installed. The app sets [current] at launch, before [App] runs.
 */
class MobiusEnvironment private constructor(
    /** The account API and the sign-in and delete-account pages. */
    val baseUrl: String,
    /** The site the app links to, e.g. to create a workspace. */
    val website: String,
    /** The scheme of [authRedirectUri], registered for this build of the app only. */
    val authScheme: String,
    val clientId: String = "mobius-mobile",
    /** Hosts the web view never loads: another environment's mobius.you, see [webViewMayLoad]. */
    internal val offLimitsHosts: Set<String> = emptySet(),
    /**
     * The only `issuer` a workspace's `/api/health` may report for the app to open it: the mobius.you
     * the workspace's Möbius signs in with. Null: the app opens any workspace without asking.
     */
    val requiredIssuer: String? = null,
) {
    val privacyPolicy: String get() = "$website/privacy"

    /** Where the authorize and delete-account pages send the browser back to. */
    val authRedirectUri: String get() = "$authScheme://auth/callback"

    /** The hosts of this mobius.you: its account API and its website. */
    private val hosts: Set<String> get() = setOfNotNull(hostOf(baseUrl), hostOf(website))

    /**
     * Whether the app's web view may load [url]; the web view stays on its page instead and the
     * app says why ([BlockedPageDialog]). The staging app keeps out of production mobius.you, so a
     * link or redirect there (from a workspace or staging.mobius.you) never signs it in to a real
     * account. The production app has no such limit.
     */
    fun webViewMayLoad(url: String): Boolean {
        if (!isHttpUrl(url)) return true
        // Ktor's parser rather than hostOf, which gives up on user info (`https://a:b@host/`). A
        // trailing dot names the same host. With hosts to keep out of, an address it can't
        // parse is kept out too, rather than risk being one of them.
        val host = runCatching { Url(url).host }.getOrNull()?.lowercase()?.trimEnd('.')
            ?: return offLimitsHosts.isEmpty()
        return host !in offLimitsHosts
    }

    companion object {
        // www: the bare domain 301s to it, and a redirected POST can come back as a GET.
        val Production = MobiusEnvironment("https://www.mobius.you", "https://mobius.you", "you.mobius.app")
        val Staging = MobiusEnvironment(
            "https://staging.mobius.you",
            "https://staging.mobius.you",
            "you.mobius.app.staging",
            offLimitsHosts = Production.hosts,
            // A developer's Möbius switches between production and staging; the staging app keeps out
            // of it while it's on production, as it keeps out of production mobius.you.
            requiredIssuer = "https://staging.mobius.you",
        )

        var current: MobiusEnvironment = Production
    }
}
