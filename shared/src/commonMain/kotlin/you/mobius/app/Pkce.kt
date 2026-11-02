package you.mobius.app

import io.ktor.http.parseQueryString
import kotlin.io.encoding.Base64

/** [size] bytes from the platform's cryptographically secure random generator. */
internal expect fun secureRandomBytes(size: Int): ByteArray

internal expect fun sha256(data: ByteArray): ByteArray

private val Base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

/** 48 random bytes make a 64-character verifier, within PKCE's 43 to 128. */
private const val VERIFIER_BYTES = 48
private const val STATE_BYTES = 24

/** One sign-in attempt's secrets (RFC 7636): sent as the challenge, and checked on return by the state. */
class PkceRequest private constructor(val verifier: String, val state: String) {
    val challenge: String = codeChallenge(verifier)

    companion object {
        fun create() = PkceRequest(randomToken(VERIFIER_BYTES), newAuthState())
    }
}

/** A fresh `state` for a page opened in the auth sheet, to check its redirect against. */
internal fun newAuthState(): String = randomToken(STATE_BYTES)

/** The S256 code challenge for [verifier]. */
fun codeChallenge(verifier: String): String = Base64Url.encode(sha256(verifier.encodeToByteArray()))

/** A URL-safe random string of [bytes] random bytes. */
internal fun randomToken(bytes: Int): String = Base64Url.encode(secureRandomBytes(bytes))

/** Compares without stopping at the first difference, so timing doesn't tell how much matched. */
internal fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
}

/** Where the authorize page sends the browser back to; registered for the app on both platforms. */
const val AUTH_CALLBACK_SCHEME = "you.mobius.app"
const val AUTH_REDIRECT_URI = "$AUTH_CALLBACK_SCHEME://auth/callback"

/** The `result` the delete-account page redirects with once the account is deleted. */
const val ACCOUNT_DELETED_RESULT = "account_deleted"

/** What the authorize or delete-account page sent back in the redirect to [AUTH_REDIRECT_URI]. */
sealed interface AuthRedirect {
    class Code(val code: String) : AuthRedirect

    /** The delete-account page deleted the account (`result=account_deleted`). */
    data object AccountDeleted : AuthRedirect

    /** The server's `error`, e.g. `access_denied`. */
    class Error(val error: String) : AuthRedirect

    /** Not this sign-in's `state`: possibly a forged or stale redirect. */
    data object StateMismatch : AuthRedirect

    data object MissingCode : AuthRedirect

    /** Not a redirect to [AUTH_REDIRECT_URI] at all. */
    data object NotCallback : AuthRedirect
}

fun parseAuthRedirect(url: String, expectedState: String): AuthRedirect {
    val withoutFragment = url.substringBefore('#')
    if (!withoutFragment.substringBefore('?').equals(AUTH_REDIRECT_URI, ignoreCase = true)) {
        return AuthRedirect.NotCallback
    }
    val query = parseQueryString(withoutFragment.substringAfter('?', ""))
    val state = query["state"]
    if (state == null || !constantTimeEquals(state, expectedState)) return AuthRedirect.StateMismatch
    query["error"]?.let { return AuthRedirect.Error(it) }
    if (query["result"] == ACCOUNT_DELETED_RESULT) return AuthRedirect.AccountDeleted
    val code = query["code"]?.takeIf { it.isNotEmpty() } ?: return AuthRedirect.MissingCode
    return AuthRedirect.Code(code)
}
