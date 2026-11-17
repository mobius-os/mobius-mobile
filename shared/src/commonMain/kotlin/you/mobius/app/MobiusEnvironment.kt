package you.mobius.app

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
) {
    /** Where the authorize and delete-account pages send the browser back to. */
    val authRedirectUri: String get() = "$authScheme://auth/callback"

    companion object {
        // www: the bare domain 301s to it, and a redirected POST can come back as a GET.
        val Production = MobiusEnvironment("https://www.mobius.you", "https://mobius.you", "you.mobius.app")
        val Staging = MobiusEnvironment(
            "https://staging.mobius.you",
            "https://staging.mobius.you",
            "you.mobius.app.staging",
        )

        var current: MobiusEnvironment = Production
    }
}
