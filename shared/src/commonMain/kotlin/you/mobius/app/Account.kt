package you.mobius.app

import androidx.compose.runtime.Composable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Keeps the account token in the platform's secure storage (Keystore-encrypted, or the Keychain). */
interface TokenStore {
    fun load(): String?
    fun save(token: String)
    fun clear()
}

@Composable
internal expect fun rememberTokenStore(): TokenStore

/** The system sign-in sheet: Custom Tabs on Android, `ASWebAuthenticationSession` on iOS. */
fun interface AuthSheet {
    /**
     * Opens [url] and returns the URL it redirected to on [AUTH_REDIRECT_URI], or null if the user
     * closed it. Throws [AuthSheetException] if it can't be opened.
     */
    suspend fun open(url: String): String?
}

class AuthSheetException(message: String) : Exception(message)

@Composable
internal expect fun rememberAuthSheet(): AuthSheet

internal expect fun deviceInfo(): DeviceInfo

sealed interface AccountState {
    /** [reason] says why, when the app signed the user out by itself. */
    data class SignedOut(val reason: SignOutReason? = null) : AccountState

    data class SignedIn(val profile: AccountProfile) : AccountState
}

sealed interface SignInResult {
    data object Success : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val error: AccountError) : SignInResult
}

sealed interface WorkspacesResult {
    data class Loaded(val workspaces: List<Workspace>) : WorkspacesResult
    data class Failed(val error: AccountError) : WorkspacesResult

    /** The server rejected the token; [Account.state] is now signed out. */
    data object SignedOut : WorkspacesResult
}

enum class SignOutReason {
    /** The server no longer accepts the token. */
    SessionExpired,
}

/** Why signing in or loading the workspaces failed; the screens show it in the user's language. */
sealed interface AccountError {
    data object Network : AccountError
    data object SignInFailed : AccountError

    /** The user declined on the sign-in page. */
    data object SignInDenied : AccountError

    /** The sign-in sheet couldn't be opened, e.g. no browser is installed. */
    data object NoBrowser : AccountError
    data object WorkspacesFailed : AccountError

    /** The server's own explanation, shown as it is. */
    data class Server(val message: String) : AccountError
}

private const val PROFILE_ID_KEY = "account_id"
private const val PROFILE_NAME_KEY = "account_name"
private const val PROFILE_EMAIL_KEY = "account_email"
private const val WORKSPACE_URLS_KEY = "account_workspace_urls"
private const val LAST_WORKSPACE_KEY = "account_last_workspace"

/**
 * The signed-in mobius.you account: the token in [tokens], the profile and the workspace
 * addresses (for notification taps) in [store].
 */
class Account(
    private val service: MobiusAccountService,
    private val tokens: TokenStore,
    private val store: KeyValueStore,
) {
    private var token: String? = tokens.load()
    private val _state = MutableStateFlow(
        if (token != null) AccountState.SignedIn(loadProfile()) else AccountState.SignedOut(),
    )
    val state: StateFlow<AccountState> = _state.asStateFlow()

    /** The signed-in user's workspace addresses, as last loaded. */
    val workspaceUrls: List<String>
        get() = if (token == null) {
            emptyList()
        } else {
            store.getString(WORKSPACE_URLS_KEY)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
        }

    /** The workspace the user opened last, to open again on launch; only one of the account's own. */
    var lastWorkspace: String?
        get() = store.getString(LAST_WORKSPACE_KEY)?.takeIf { it in workspaceUrls }
        set(value) = store.putString(LAST_WORKSPACE_KEY, value.orEmpty())

    /** With [forceLogin], the login page shows even if the browser is signed in, to use another account. */
    suspend fun signIn(sheet: AuthSheet, device: DeviceInfo, forceLogin: Boolean = false): SignInResult {
        _state.value = AccountState.SignedOut()
        val pkce = PkceRequest.create()
        val redirect = try {
            sheet.open(service.authorizeUrl(pkce.challenge, pkce.state, forceLogin)) ?: return SignInResult.Cancelled
        } catch (_: AuthSheetException) {
            return SignInResult.Failed(AccountError.NoBrowser)
        }
        val code = when (val parsed = parseAuthRedirect(redirect, pkce.state)) {
            is AuthRedirect.Code -> parsed.code

            is AuthRedirect.Error -> return SignInResult.Failed(
                if (parsed.error == "access_denied") AccountError.SignInDenied else AccountError.SignInFailed,
            )

            else -> return SignInResult.Failed(AccountError.SignInFailed)
        }
        val session = try {
            service.exchange(code, pkce.verifier, device)
        } catch (e: AccountException) {
            return SignInResult.Failed(e.toError(AccountError.SignInFailed))
        }
        tokens.save(session.token)
        token = session.token
        saveProfile(session.account)
        _state.value = AccountState.SignedIn(session.account)
        return SignInResult.Success
    }

    suspend fun loadWorkspaces(): WorkspacesResult {
        val current = token ?: return WorkspacesResult.SignedOut
        return try {
            val workspaces = service.workspaces(current)
            store.putString(WORKSPACE_URLS_KEY, workspaces.joinToString("\n") { it.url })
            WorkspacesResult.Loaded(workspaces)
        } catch (_: AccountException.Unauthorized) {
            // Only if it's still the same session; the user may have signed out and in meanwhile.
            if (token == current) forget(SignOutReason.SessionExpired)
            WorkspacesResult.SignedOut
        } catch (e: AccountException) {
            WorkspacesResult.Failed(e.toError(AccountError.WorkspacesFailed))
        }
    }

    /** Signs out locally straight away, then tells the server; that failing (offline) doesn't matter. */
    suspend fun signOut() {
        val current = token ?: return
        forget(null)
        try {
            service.revoke(current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: AccountException) {
        }
    }

    private fun forget(reason: SignOutReason?) {
        tokens.clear()
        token = null
        listOf(PROFILE_ID_KEY, PROFILE_NAME_KEY, PROFILE_EMAIL_KEY, WORKSPACE_URLS_KEY, LAST_WORKSPACE_KEY).forEach {
            store.putString(it, "")
        }
        _state.value = AccountState.SignedOut(reason)
    }

    private fun loadProfile() = AccountProfile(
        id = store.getString(PROFILE_ID_KEY).orEmpty(),
        email = store.getString(PROFILE_EMAIL_KEY).orEmpty(),
        name = store.getString(PROFILE_NAME_KEY).orEmpty(),
    )

    private fun saveProfile(profile: AccountProfile) {
        store.putString(PROFILE_ID_KEY, profile.id)
        store.putString(PROFILE_NAME_KEY, profile.name)
        store.putString(PROFILE_EMAIL_KEY, profile.email)
    }
}

private fun AccountException.toError(fallback: AccountError): AccountError = when (this) {
    is AccountException.Network -> AccountError.Network
    is AccountException.Server -> serverMessage?.takeIf { it.isNotBlank() }?.let(AccountError::Server) ?: fallback
    is AccountException.Unauthorized -> fallback
}

/** The workspace a notification for [target] may open: one of the signed-in account's. Never other sites. */
fun notificationWorkspace(target: String, accountWorkspaces: List<String>): String? =
    accountWorkspaces.firstOrNull { isSameSite(it, target) }
