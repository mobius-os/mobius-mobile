package you.mobius.app

import androidx.compose.runtime.Composable
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
     * Opens [url] and returns the URL it redirected to on [MobiusEnvironment.authRedirectUri], or null if the user
     * closed it. Throws [AuthSheetException] if it can't be opened.
     */
    suspend fun open(url: String): String?
}

class AuthSheetException(message: String) : Exception(message)

@Composable
internal expect fun rememberAuthSheet(): AuthSheet

internal expect fun deviceInfo(): DeviceInfo

/**
 * What the platform keeps for the signed-in user outside [KeyValueStore] and [TokenStore]: the
 * workspace sites' cookies and storage, and the grants and copies of files and folders the user
 * shared with them. [wipe] removes it all when the account is deleted. Called on the main thread.
 */
fun interface LocalAccountData {
    suspend fun wipe()
}

@Composable
internal expect fun rememberLocalAccountData(): LocalAccountData

sealed interface AccountState {
    /** [reason] says why, when the app signed the user out by itself. */
    data class SignedOut(val reason: SignOutReason? = null) : AccountState

    /** With [needsAiConsent], no workspace may open until [Account.agreeToAiSharing]. */
    data class SignedIn(val profile: AccountProfile, val needsAiConsent: Boolean = false) : AccountState
}

sealed interface SignInResult {
    data object Success : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val error: AccountError) : SignInResult
}

sealed interface DeleteAccountResult {
    /** The account is deleted, and everything the app kept for it is gone; [Account.state] is signed out. */
    data object Deleted : DeleteAccountResult

    /** The user closed the page or backed out on it; the session is kept. */
    data object Cancelled : DeleteAccountResult

    /** The session is kept. */
    data class Failed(val error: AccountError) : DeleteAccountResult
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

    /** The user deleted the account. */
    AccountDeleted,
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

    /** The delete-account page didn't confirm that the account was deleted. */
    data object DeleteAccountFailed : AccountError

    /** The page deleted an account, but not this one: the user signed in there as someone else. */
    data object OtherAccountDeleted : AccountError

    /** The server's own explanation, shown as it is. */
    data class Server(val message: String) : AccountError
}

private const val PROFILE_ID_KEY = "account_id"
private const val PROFILE_NAME_KEY = "account_name"
private const val PROFILE_EMAIL_KEY = "account_email"
private const val WORKSPACE_URLS_KEY = "account_workspace_urls"
private const val LAST_WORKSPACE_KEY = "account_last_workspace"
private const val WEB_SESSIONS_KEY = "account_web_sessions"

/**
 * The IDs of the accounts that agreed to sharing data with AI companies. Kept after signing out, so
 * signing in again doesn't ask again. When [AiConsentScreen] names more data or companies, use a new
 * key: the old answers don't cover them.
 */
private const val AI_CONSENT_KEY = "ai_consent_accounts_2"

/**
 * When the delete-account page was opened (epoch milliseconds), while it may be deleting the account.
 * If the app is stopped before the page's answer arrives (rotation, Android ending the process), a
 * 401 within [DELETE_PENDING_WINDOW] then means the account was deleted, and everything is wiped,
 * not just the session. Later, a 401 is an ordinary expired session again.
 */
private const val DELETE_PENDING_KEY = "account_delete_pending"
private val DELETE_PENDING_WINDOW = 1.hours

/** How long a deleted account's wipe waits for the platform to remove the web view's data. */
private val LOCAL_DATA_WIPE_TIMEOUT = 10.seconds

/**
 * The signed-in mobius.you account: the token in [tokens], the profile and the workspace
 * addresses (for notification taps) in [store]. With [webSessionHandoff], the web view is signed in
 * with it too ([needsWebSession]). With [asksAiConsent], each account must agree to sharing data with
 * AI companies ([AccountState.SignedIn.needsAiConsent]). [localData] is the rest the app keeps for
 * the user, wiped when the account is deleted.
 */
class Account(
    private val service: MobiusAccountService,
    private val tokens: TokenStore,
    private val store: KeyValueStore,
    private val webSessionHandoff: Boolean = WEB_SESSION_HANDOFF,
    internal val asksAiConsent: Boolean = ASKS_AI_CONSENT,
    private val localData: LocalAccountData = LocalAccountData {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private var token: String? = loadToken()
    private val _state = MutableStateFlow(
        if (token != null) signedIn(loadProfile()) else AccountState.SignedOut(),
    )
    val state: StateFlow<AccountState> = _state.asStateFlow()

    /**
     * Held while a deleted account's data is wiped, and by sign-in and sign-out to change the session:
     * a new session only starts once the wipe is done, so the wipe can't sign it out or remove its data.
     */
    private val sessionLock = Mutex()

    /** The signed-in user's workspace addresses, as last loaded. */
    val workspaceUrls: List<String>
        get() = if (token == null) {
            emptyList()
        } else {
            storedLines(WORKSPACE_URLS_KEY)
        }

    /**
     * Whether the delete-account page was opened lately and its answer never arrived: the account may
     * be deleted, which the server's answer to the next request tells.
     */
    val deletionPending: Boolean
        get() = store.getString(DELETE_PENDING_KEY)?.toLongOrNull()
            ?.let { now() - it in 0..DELETE_PENDING_WINDOW.inWholeMilliseconds } == true

    /** The workspace the user opened last, to open again on launch; only one of the account's own. */
    var lastWorkspace: String?
        get() = store.getString(LAST_WORKSPACE_KEY)?.takeIf { it in workspaceUrls }
        set(value) = store.putString(LAST_WORKSPACE_KEY, value.orEmpty())

    /** The workspaces whose web session link the web view used since the user signed in to the app. */
    private val webSessions: Set<String>
        get() = storedLines(WEB_SESSIONS_KEY).toSet()

    /**
     * Whether [workspace] should open through [webSessionPage] first: the web view keeps its own
     * cookies, so after signing in to the app it isn't signed in to mobius.you yet. Stays true until
     * [webSessionDone], so a link that was never used (offline, app closed) is asked for again.
     */
    fun needsWebSession(workspace: String): Boolean = webSessionHandoff && token != null && workspace !in webSessions

    /**
     * The page to open [workspace] with so that it starts on [page] signed in: a one-time mobius.you
     * page, or [page] itself if that can't be had (offline), and the workspace asks to sign in as
     * before. Null if the server rejected the token; [state] is then signed out.
     */
    suspend fun webSessionPage(workspace: String, page: String): FirstPage? {
        val current = token ?: return null
        return try {
            val first = service.webSession(current, page)
            // Signed out (and maybe in again) meanwhile: the page is for the old session.
            if (token != current) return null
            sessionAccepted()
            first
        } catch (_: AccountException.Unauthorized) {
            sessionRejected(current)
            null
        } catch (_: AccountException) {
            FirstPage(page)
        }
    }

    /** The web view got to [workspace] through the [webSessionPage] page, so it's signed in to mobius.you. */
    fun webSessionDone(workspace: String) {
        if (token == null || workspace in webSessions) return
        store.putString(WEB_SESSIONS_KEY, (webSessions + workspace).joinToString("\n"))
    }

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
        sessionLock.withLock {
            tokens.save(session.token)
            token = session.token
            saveProfile(session.account)
            // A new session: the web view may still be signed in as whoever used the app before.
            store.putString(WEB_SESSIONS_KEY, "")
            _state.value = signedIn(session.account)
        }
        return SignInResult.Success
    }

    /** The signed-in user agreed to sharing data with AI companies: their workspaces may open. */
    fun agreeToAiSharing() = answerAiConsent(agreed = true)

    /** The signed-in user takes that back: no workspace opens until they agree again. */
    fun withdrawAiConsent() = answerAiConsent(agreed = false)

    private fun answerAiConsent(agreed: Boolean) {
        if (token == null) return
        saveAiConsent(agreed)
        _state.value = signedIn(loadProfile())
    }

    suspend fun loadWorkspaces(): WorkspacesResult {
        val current = token ?: return WorkspacesResult.SignedOut
        return try {
            val workspaces = service.workspaces(current)
            // Signed out (and maybe in again) meanwhile: these are the old session's workspaces.
            if (token != current) return WorkspacesResult.SignedOut
            store.putString(WORKSPACE_URLS_KEY, workspaces.joinToString("\n") { it.url })
            sessionAccepted()
            WorkspacesResult.Loaded(workspaces)
        } catch (_: AccountException.Unauthorized) {
            sessionRejected(current)
            WorkspacesResult.SignedOut
        } catch (e: AccountException) {
            WorkspacesResult.Failed(e.toError(AccountError.WorkspacesFailed))
        }
    }

    /**
     * Signs out locally straight away (after a running wipe, which signs out anyway), then tells the
     * server; that failing (offline) doesn't matter. The push token is deleted too, so the account's
     * workspaces can't send to this phone any more; [PushBridge] sees to that by itself.
     */
    suspend fun signOut() {
        val current = sessionLock.withLock {
            token?.also {
                forget(null)
                PushBridge.deleteToken()
            }
        } ?: return
        try {
            service.revoke(current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: AccountException) {
        }
    }

    /**
     * Opens the delete-account page in [sheet], where the user signs in again, confirms and the server
     * deletes the account. Only when it redirects back with this attempt's `state` and
     * `result=account_deleted`, and the server then rejects this app's token too, is everything the
     * app keeps for the user wiped; otherwise the session stays. If the app is stopped before that,
     * the wipe happens at the server's next 401 instead ([deletionPending]).
     */
    suspend fun deleteAccount(sheet: AuthSheet): DeleteAccountResult {
        val current = token ?: return DeleteAccountResult.Failed(AccountError.DeleteAccountFailed)
        val state = newAuthState()
        store.putString(DELETE_PENDING_KEY, now().toString())
        val answer = openDeletePage(sheet, state)
        if (answer != null) {
            store.putString(DELETE_PENDING_KEY, "")
            return answer
        }
        return confirmDeleted(current)
    }

    /** What the page answered, or null if it says an account was deleted. */
    private suspend fun openDeletePage(sheet: AuthSheet, state: String): DeleteAccountResult? {
        val redirect = try {
            sheet.open(service.deleteAccountUrl(state)) ?: return DeleteAccountResult.Cancelled
        } catch (_: AuthSheetException) {
            return DeleteAccountResult.Failed(AccountError.NoBrowser)
        }
        return when (val parsed = parseAuthRedirect(redirect, state)) {
            AuthRedirect.AccountDeleted -> null

            is AuthRedirect.Error -> if (parsed.error == "access_denied") {
                DeleteAccountResult.Cancelled
            } else {
                DeleteAccountResult.Failed(AccountError.DeleteAccountFailed)
            }

            else -> DeleteAccountResult.Failed(AccountError.DeleteAccountFailed)
        }
    }

    /**
     * The page deleted whichever account the user signed in to there; it's this one only if the server
     * now rejects [current] (deleting revokes its tokens).
     */
    private suspend fun confirmDeleted(current: String): DeleteAccountResult = try {
        service.workspaces(current)
        if (token == current) sessionAccepted()
        DeleteAccountResult.Failed(AccountError.OtherAccountDeleted)
    } catch (_: AccountException.Unauthorized) {
        wipe(current)
        DeleteAccountResult.Deleted
    } catch (e: AccountException) {
        // Can't tell now (offline); [deletionPending] stays, so the next 401 wipes.
        DeleteAccountResult.Failed(e.toError(AccountError.DeleteAccountFailed))
    }

    /**
     * Removes everything the app keeps for the deleted account of [current]; the server already
     * revoked the token. Once started it finishes, even if the screen that started it goes away
     * (signing out does that), as nothing would wipe what's left later: signing out ends the
     * pending deletion.
     */
    private suspend fun wipe(current: String) = withContext(NonCancellable) {
        sessionLock.withLock {
            // Another account signed in since: wiping now would remove its session and data.
            if (token != current && token != null) return@withLock
            try {
                // Bounded, as sign-in and sign-out wait for it: a platform that never answers
                // must not lock the user out. What it hasn't removed by then can't sign anyone in.
                withTimeoutOrNull(LOCAL_DATA_WIPE_TIMEOUT) { localData.wipe() }
            } catch (_: Exception) {
                // The account is gone either way; what's left can't sign anyone in.
            }
            saveAiConsent(false)
            forget(SignOutReason.AccountDeleted)
            store.forgetRecentFiles()
            store.forgetSharedFolders()
            PushBridge.deleteToken()
        }
    }

    /** The server took the token, so the account wasn't deleted (that revokes it). */
    private fun sessionAccepted() {
        store.putString(DELETE_PENDING_KEY, "")
    }

    /**
     * The server rejected [current]: deleted on the delete-account page, if one was open lately; else
     * expired. Nothing to do if the user signed out (and maybe in again) meanwhile.
     */
    private suspend fun sessionRejected(current: String) {
        if (token != current) return
        if (deletionPending) wipe(current) else forget(SignOutReason.SessionExpired)
    }

    /**
     * The saved token, or null if the app doesn't know whose it is: it's then removed, and the user signs in
     * again. On iOS the Keychain keeps the token when the app is deleted, but [store] is gone, and
     * without the account's ID no answer to AI data sharing can be saved.
     */
    private fun loadToken(): String? {
        val saved = tokens.load() ?: return null
        if (loadProfile().id.isNotBlank()) return saved
        tokens.clear()
        return null
    }

    private fun forget(reason: SignOutReason?) {
        tokens.clear()
        token = null
        listOf(
            PROFILE_ID_KEY,
            PROFILE_NAME_KEY,
            PROFILE_EMAIL_KEY,
            WORKSPACE_URLS_KEY,
            LAST_WORKSPACE_KEY,
            WEB_SESSIONS_KEY,
            DELETE_PENDING_KEY,
        ).forEach { store.putString(it, "") }
        _state.value = AccountState.SignedOut(reason)
    }

    private fun signedIn(profile: AccountProfile) = AccountState.SignedIn(
        profile,
        needsAiConsent = asksAiConsent && profile.id !in storedLines(AI_CONSENT_KEY),
    )

    private fun saveAiConsent(agreed: Boolean) {
        val id = loadProfile().id
        val accounts = storedLines(AI_CONSENT_KEY).toSet()
        store.putString(AI_CONSENT_KEY, (if (agreed) accounts + id else accounts - id).joinToString("\n"))
    }

    private fun storedLines(key: String) = store.getString(key)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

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
