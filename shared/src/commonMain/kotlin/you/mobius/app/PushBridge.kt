package you.mobius.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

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
     * Deletes the push token, so the workspaces that registered it can't send to this phone any more.
     * Installed by the app layer; a later registration gets a new token.
     */
    var tokenDeletionHandler: (() -> Unit)? = null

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
        val handler = registrationHandler ?: return onResult(null)
        pendingRegistrations += onResult
        if (pendingRegistrations.size == 1) handler()
    }

    fun registrationFinished(token: String?) {
        if (token != null) _token.value = token
        val callbacks = pendingRegistrations.toList()
        pendingRegistrations.clear()
        callbacks.forEach { it(token) }
    }

    /** Firebase rotated the token. Only passed on once the page has registered. */
    fun updateToken(token: String) {
        if (_token.value != null) _token.value = token
    }

    /** Forgets the token and deletes it, when the account is deleted. */
    internal fun deleteToken() {
        _token.value = null
        tokenDeletionHandler?.invoke()
    }

    fun openFromNotification(url: String) {
        _notificationUrl.value = url
    }

    internal fun notificationHandled() {
        _notificationUrl.value = null
    }
}
