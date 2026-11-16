package you.mobius.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.parseQueryString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** What the fake server does; changes apply to the next call. */
data class FakeServerConfig(val workspaces: Int = 3, val failure: FakeFailure = FakeFailure.None)

enum class FakeFailure { None, SignInNetwork, WorkspacesNetwork, WorkspacesUnauthorized }

private const val FAKE_CODE = "fake-code"
private const val FAKE_TOKEN = "fake-token"

/** Opened by [FakeAuthSheet], which answers it from the fake sign-in dialog. */
private const val FAKE_AUTHORIZE_URL = "fake://authorize"
private const val FAKE_DELETE_ACCOUNT_URL = "fake://delete-account"

/**
 * A stand-in for mobius.you for development, used with [FakeAuthSheet]. It checks the PKCE
 * verifier against the challenge like the server does, and only accepts its own token, so a real
 * token gets 401.
 */
class FakeMobiusAccountService(private val config: () -> FakeServerConfig, private val latencyMillis: Long = 600) :
    MobiusAccountService {
    private var challenge: String? = null

    override fun authorizeUrl(codeChallenge: String, state: String, forceLogin: Boolean): String {
        challenge = codeChallenge
        return "$FAKE_AUTHORIZE_URL?state=$state"
    }

    override fun deleteAccountUrl(state: String): String = "$FAKE_DELETE_ACCOUNT_URL?state=$state"

    override suspend fun exchange(code: String, codeVerifier: String, device: DeviceInfo): AccountSession {
        delay(latencyMillis)
        if (config().failure == FakeFailure.SignInNetwork) throw AccountException.Network()
        if (code != FAKE_CODE || challenge == null || codeChallenge(codeVerifier) != challenge) {
            throw AccountException.Server("invalid_grant", "The sign-in code is invalid or expired.")
        }
        challenge = null
        return AccountSession(FAKE_TOKEN, AccountProfile("acc_fake", "test@example.com", "Test User"))
    }

    override suspend fun workspaces(token: String): List<Workspace> {
        delay(latencyMillis)
        val config = config()
        if (config.failure == FakeFailure.WorkspacesNetwork) throw AccountException.Network()
        if (token != FAKE_TOKEN || config.failure == FakeFailure.WorkspacesUnauthorized) {
            throw AccountException.Unauthorized()
        }
        return FakeWorkspaces.take(config.workspaces)
    }

    /** Opens the workspace straight away: the fake sign-in has no web session to hand over. */
    override suspend fun webSession(token: String, returnTo: String): FirstPage {
        delay(latencyMillis)
        if (token != FAKE_TOKEN) throw AccountException.Unauthorized()
        return FirstPage(returnTo)
    }

    override suspend fun revoke(token: String) {
        delay(latencyMillis)
    }
}

// Real sites, so opening one in the web view shows a page.
private val FakeWorkspaces = listOf(
    Workspace("mob_1", "Acme", "https://example.com", STATUS_RUNNING),
    Workspace("mob_2", "Side project", "https://example.org", "starting"),
    Workspace("mob_3", "Archive", "https://example.net", "stopped"),
)

/** How the fake sign-in or delete-account dialog answers. */
enum class FakeAuthAnswer { Approve, Deny, WrongState, Cancel }

/**
 * Opens the fake sign-in or delete-account dialog ([FakeAuthDialog]) instead of a browser, for
 * [FakeMobiusAccountService].
 */
class FakeAuthSheet : AuthSheet {
    /** Set while the dialog is open; completing it closes it. */
    var request: CompletableDeferred<FakeAuthAnswer>? by mutableStateOf(null)
        private set

    /** Whether the open dialog is the delete-account page rather than the sign-in page. */
    var deletingAccount by mutableStateOf(false)
        private set

    override suspend fun open(url: String): String? {
        val state = parseQueryString(url.substringAfter('?', ""))["state"].orEmpty()
        val deleting = url.startsWith(FAKE_DELETE_ACCOUNT_URL)
        // What the page sends back when the user goes ahead: a sign-in code, or the account deleted.
        val success = if (deleting) "result=$ACCOUNT_DELETED_RESULT" else "code=$FAKE_CODE"
        val answer = CompletableDeferred<FakeAuthAnswer>()
        deletingAccount = deleting
        request = answer
        try {
            val redirect = MobiusEnvironment.current.authRedirectUri
            return when (answer.await()) {
                FakeAuthAnswer.Approve -> "$redirect?$success&state=$state"
                FakeAuthAnswer.Deny -> "$redirect?error=access_denied&state=$state"
                FakeAuthAnswer.WrongState -> "$redirect?$success&state=forged"
                FakeAuthAnswer.Cancel -> null
            }
        } finally {
            request = null
        }
    }
}

/** The fake server's sign-in or delete-account page, as a dialog: each button is one way it can end. */
@Composable
internal fun FakeAuthDialog(sheet: FakeAuthSheet) {
    val request = sheet.request ?: return
    AlertDialog(
        onDismissRequest = { request.complete(FakeAuthAnswer.Cancel) },
        title = { Text(if (sheet.deletingAccount) "Fake account deletion" else "Fake sign-in") },
        text = {
            Column {
                Text(
                    if (sheet.deletingAccount) {
                        "Delete Test User (test@example.com) for good?"
                    } else {
                        "Sign in as Test User (test@example.com)?"
                    },
                )
                TextButton(onClick = { request.complete(FakeAuthAnswer.Deny) }) { Text("Deny (access_denied)") }
                TextButton(onClick = { request.complete(FakeAuthAnswer.WrongState) }) { Text("Return a wrong state") }
            }
        },
        confirmButton = {
            TextButton(onClick = { request.complete(FakeAuthAnswer.Approve) }) { Text("Continue") }
        },
        dismissButton = {
            TextButton(onClick = { request.complete(FakeAuthAnswer.Cancel) }) { Text("Cancel") }
        },
    )
}
