package you.mobius.app

import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/** Set while the push token of a signed-out account still has to be deleted, see [PushBridge.deleteToken]. */
private const val TOKEN_DELETION_KEY = "push_token_deletion"

/**
 * Connects the native push setup (Firebase, in the Android and iOS app layers) with the shared UI
 * and the workspace page. The app layers call it on the main thread.
 */
object PushBridge {
    /**
     * Asks for notification permission and fetches the push token, then calls [registrationFinished].
     * Installed by the app layer; while it's missing, push isn't available.
     */
    var registrationHandler: (() -> Unit)? = null

    /**
     * Deletes the push token, so the workspaces that registered it can't send to this phone any more,
     * then calls [tokenDeletionFinished]. Installed by the app layer; a later registration gets a new token.
     */
    var tokenDeletionHandler: (() -> Unit)? = null

    /**
     * Whether the token of an account that is gone from this phone isn't deleted yet (offline). Until it
     * is, its workspaces can still send here: don't show their notifications.
     */
    @Volatile
    var tokenDeletionPending = false
        private set

    /** Remembers [tokenDeletionPending] for the next launch. */
    private var store: KeyValueStore? = null
    private var deletingToken = false

    /** [registrationHandler] runs and hasn't called [registrationFinished] yet, maybe for an account that signed out. */
    private var registering = false
    private val pendingRegistrations = mutableListOf<(String?) -> Unit>()
    private val _token = MutableStateFlow<String?>(null)
    private val _notificationUrl = MutableStateFlow<String?>(null)

    /** The push token, once the page has registered for push and permission was granted. */
    val token: StateFlow<String?> = _token.asStateFlow()

    /** New tokens after the first one, for pages that already registered. */
    internal val tokenRefreshes: Flow<String> = flow {
        var previous = token.value
        token.collect { current ->
            if (current != null && previous != null && current != previous) emit(current)
            previous = current
        }
    }

    /** The page a tapped notification should open, until the UI handles it. */
    val notificationUrl: StateFlow<String?> = _notificationUrl.asStateFlow()

    /** Called by the page bridge; [onResult] gets the token, or null if push isn't allowed or available. */
    internal fun requestRegistration(onResult: (String?) -> Unit) {
        if (registrationHandler == null) return onResult(null)
        pendingRegistrations += onResult
        if (pendingRegistrations.size == 1) register()
    }

    /**
     * An earlier account's token is deleted first: Firebase could hand out that same token again, which
     * its workspaces still know, and deleting it later would end this registration.
     */
    private fun register() {
        if (tokenDeletionPending) return retryTokenDeletion()
        val handler = registrationHandler ?: return answerRegistrations(null)
        registering = true
        handler()
    }

    fun registrationFinished(token: String?) {
        if (!registering) return
        registering = false
        // Signed out meanwhile: this answer is for the account that is gone, not for who waits now.
        if (tokenDeletionPending) return retryTokenDeletion()
        if (token != null) _token.value = token
        answerRegistrations(token)
    }

    private fun answerRegistrations(token: String?) {
        val callbacks = pendingRegistrations.toList()
        pendingRegistrations.clear()
        callbacks.forEach { it(token) }
    }

    /** Firebase rotated the token. Only passed on once the page has registered. */
    fun updateToken(token: String) {
        if (_token.value != null) _token.value = token
    }

    /**
     * Forgets the token and deletes it, when the user signs out or the account is deleted. Doesn't wait
     * for it; when it fails (offline), [retryTokenDeletion] and the next registration try again.
     */
    internal fun deleteToken() {
        _token.value = null
        answerRegistrations(null)
        // No push in this build, so there's no token.
        if (tokenDeletionHandler == null) return
        setTokenDeletionPending(true)
        retryTokenDeletion()
    }

    /** Picks up a deletion from before the app was restarted. Before anything can register for push. */
    internal fun restoreTokenDeletion(store: KeyValueStore) {
        this.store = store
        if (store.getString(TOKEN_DELETION_KEY) != null) tokenDeletionPending = true
    }

    /**
     * Deletes the token if that's still to be done. A registration that is still running finishes first:
     * its token would be left over, and its answer couldn't be told from the next account's.
     */
    internal fun retryTokenDeletion() {
        if (!tokenDeletionPending || deletingToken || registering) return
        val handler = tokenDeletionHandler ?: return answerRegistrations(null)
        deletingToken = true
        handler()
    }

    fun tokenDeletionFinished(deleted: Boolean) {
        deletingToken = false
        if (deleted) setTokenDeletionPending(false)
        if (pendingRegistrations.isEmpty()) return
        if (deleted) register() else answerRegistrations(null)
    }

    private fun setTokenDeletionPending(pending: Boolean) {
        tokenDeletionPending = pending
        if (pending) store?.putString(TOKEN_DELETION_KEY, "true") else store?.remove(TOKEN_DELETION_KEY)
    }

    fun openFromNotification(url: String) {
        _notificationUrl.value = url
    }

    internal fun notificationHandled() {
        _notificationUrl.value = null
    }
}
