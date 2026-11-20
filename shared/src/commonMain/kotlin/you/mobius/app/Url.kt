package you.mobius.app

private val UrlRegex = Regex("""^https?://([^/:?#\s]+)(:\d{1,5})?([/?#]\S*)?$""", RegexOption.IGNORE_CASE)

fun displayUrl(url: String): String = url.substringAfter("://").trimEnd('/')

fun hostOf(url: String): String? = UrlRegex.matchEntire(url)?.groupValues?.get(1)?.lowercase()

/** Scheme, host and port, as in JS `location.origin`, e.g. `https://app.example.com:8443`. */
fun originOf(url: String): String? = UrlRegex.matchEntire(url)?.let { match ->
    val scheme = url.substringBefore("://").lowercase()
    val defaultPort = if (scheme == "https") ":443" else ":80"
    val port = match.groupValues[2].takeUnless { it == defaultPort }.orEmpty()
    "$scheme://${match.groupValues[1].lowercase()}$port"
}

/** Back navigation stays inside the workspace; earlier pages on other sites are sign-in steps. */
fun isSameSite(url: String, other: String): Boolean = hostOf(url)?.let { it == hostOf(other) } ?: false

/** Schemes a web view loads itself; a link with any other scheme is for another app. */
internal val webSchemes = setOf("http", "https", "about", "data", "blob", "javascript", "file")

private val SchemeRegex = Regex("""^([a-z][a-z0-9+.-]*):""", RegexOption.IGNORE_CASE)

/** The lowercase scheme of [url], such as `mailto`, or null if it has none. */
internal fun schemeOf(url: String): String? = SchemeRegex.find(url)?.groupValues?.get(1)?.lowercase()

/** Whether [url] is an http(s) address, which a browser can open. */
internal fun isHttpUrl(url: String): Boolean = schemeOf(url) == "http" || schemeOf(url) == "https"

/** Where a link to a new window (`target="_blank"`, `window.open`) opens. */
internal enum class NewWindowLink {
    /** A page of the same site: in the web view, where Back returns from it. */
    WebView,

    /** Another site: in the browser, as Back can't leave it in the web view. */
    Browser,

    /** No http(s) address (`about:blank`, `blob:`, …): in the web view it would replace the page with one Back can't leave. */
    Ignored,

    /** A page this build mustn't open ([MobiusEnvironment.webViewMayLoad]): not opened, and the app says why. */
    Blocked,
}

/** Where a new-window link to [url] opens from the page at [current]. Links for other apps are handled before. */
internal fun newWindowLink(url: String, current: String?): NewWindowLink = when {
    !isHttpUrl(url) -> NewWindowLink.Ignored
    !MobiusEnvironment.current.webViewMayLoad(url) -> NewWindowLink.Blocked
    current == null || isSameSite(url, current) -> NewWindowLink.WebView
    else -> NewWindowLink.Browser
}
