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
    /** [message] says why, when the app signed the user out by itself. */
    data class SignedOut(val message: String? = null) : AccountState

    data class SignedIn(val profile: AccountProfile) : AccountState
}

sealed interface SignInResult {
    data object Success : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val message: String) : SignInResult
}

sealed interface WorkspacesResult {
    data class Loaded(val workspaces: List<Workspace>) : WorkspacesResult
    data class Failed(val message: String) : WorkspacesResult

    /** The server rejected the token; [Account.state] is now signed out. */
    data object SignedOut : WorkspacesResult
}

const val SIGNED_OUT_MESSAGE = "You were signed out"
private const val NETWORK_MESSAGE = "Couldn't reach Möbius. Check your connection and try again."
private const val SIGN_IN_FAILED_MESSAGE = "Sign-in didn't work. Please try again."
private const val SIGN_IN_DENIED_MESSAGE = "Sign-in was cancelled on mobius.you."
private const val SHEET_FAILED_MESSAGE = "Couldn't open the sign-in page. Is a web browser installed?"
private const val WORKSPACES_FAILED_MESSAGE = "Couldn't load your workspaces. Please try again."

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
            return SignInResult.Failed(SHEET_FAILED_MESSAGE)
        }
        val code = when (val parsed = parseAuthRedirect(redirect, pkce.state)) {
            is AuthRedirect.Code -> parsed.code

            is AuthRedirect.Error -> return SignInResult.Failed(
                if (parsed.error == "access_denied") SIGN_IN_DENIED_MESSAGE else SIGN_IN_FAILED_MESSAGE,
            )

            else -> return SignInResult.Failed(SIGN_IN_FAILED_MESSAGE)
        }
        val session = try {
            service.exchange(code, pkce.verifier, device)
        } catch (e: AccountException) {
            return SignInResult.Failed(e.toMessage(SIGN_IN_FAILED_MESSAGE))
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
            if (token == current) forget(SIGNED_OUT_MESSAGE)
            WorkspacesResult.SignedOut
        } catch (e: AccountException) {
            WorkspacesResult.Failed(e.toMessage(WORKSPACES_FAILED_MESSAGE))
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

    private fun forget(message: String?) {
        tokens.clear()
        token = null
        listOf(PROFILE_ID_KEY, PROFILE_NAME_KEY, PROFILE_EMAIL_KEY, WORKSPACE_URLS_KEY, LAST_WORKSPACE_KEY).forEach {
            store.putString(it, "")
        }
        _state.value = AccountState.SignedOut(message)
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

private fun AccountException.toMessage(fallback: String): String = when (this) {
    is AccountException.Network -> NETWORK_MESSAGE
    is AccountException.Server -> serverMessage?.takeIf { it.isNotBlank() } ?: fallback
    is AccountException.Unauthorized -> fallback
}

/** The workspace a notification for [target] may open: one of the signed-in account's. Never other sites. */
fun notificationWorkspace(target: String, accountWorkspaces: List<String>): String? =
    accountWorkspaces.firstOrNull { isSameSite(it, target) }
