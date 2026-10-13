package you.mobius.app

private val UrlRegex = Regex("""^https?://([^/:?#\s]+)(:\d{1,5})?([/?#]\S*)?$""", RegexOption.IGNORE_CASE)
private val Ipv4Regex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
private val DomainRegex = Regex("""^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$""", RegexOption.IGNORE_CASE)

fun normalizeUrl(input: String): String {
    val trimmed = input.trim()
    return if ("://" in trimmed) trimmed else "https://$trimmed"
}

fun isValidUrl(input: String): Boolean {
    if (input.isBlank()) return false
    val match = UrlRegex.matchEntire(normalizeUrl(input)) ?: return false
    val host = match.groupValues[1]
    return host.equals("localhost", ignoreCase = true) ||
        Ipv4Regex.matchEntire(host)?.groupValues?.drop(1)?.all { it.toInt() <= 255 } == true ||
        DomainRegex.matches(host)
}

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
