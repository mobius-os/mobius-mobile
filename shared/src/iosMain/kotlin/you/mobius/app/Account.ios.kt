package you.mobius.app

import androidx.compose.runtime.Composable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AuthenticationServices.ASPresentationAnchor
import platform.AuthenticationServices.ASWebAuthenticationPresentationContextProvidingProtocol
import platform.AuthenticationServices.ASWebAuthenticationSession
import platform.AuthenticationServices.ASWebAuthenticationSessionErrorCodeCanceledLogin
import platform.AuthenticationServices.ASWebAuthenticationSessionErrorDomain
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
internal actual fun secureRandomBytes(size: Int): ByteArray {
    val bytes = ByteArray(size)
    val status = bytes.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) }
    check(status == errSecSuccess) { "SecRandomCopyBytes failed: $status" }
    return bytes
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun sha256(data: ByteArray): ByteArray {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    // usePinned can't take an empty array's address, so hash a 1-byte buffer with length 0 then.
    val input = data.takeIf { it.isNotEmpty() } ?: ByteArray(1)
    input.usePinned { pinnedInput ->
        digest.usePinned { pinnedDigest ->
            CC_SHA256(pinnedInput.addressOf(0), data.size.convert(), pinnedDigest.addressOf(0))
        }
    }
    return digest.asByteArray()
}

internal actual fun deviceInfo() = DeviceInfo(name = UIDevice.currentDevice.name, platform = "ios")

@OptIn(ExperimentalNativeApi::class)
@Composable
internal actual fun isDebugBuild(): Boolean = kotlin.native.Platform.isDebugBinary

@Composable
internal actual fun rememberTokenStore(): TokenStore = KeychainTokenStore

/** The token as a Keychain item, readable only on this device and once it has been unlocked after a restart. */
@OptIn(ExperimentalForeignApi::class)
private object KeychainTokenStore : TokenStore {
    private const val SERVICE = "you.mobius.app.account"
    private const val ACCOUNT = "token"

    override fun load(): String? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = withQuery(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne) {
            SecItemCopyMatching(it, result.ptr)
        }
        if (status != errSecSuccess) return null
        val data = CFBridgingRelease(result.value) as? NSData ?: return null
        @OptIn(BetaInteropApi::class)
        NSString.create(data, NSUTF8StringEncoding)?.toString()
    }

    override fun save(token: String) {
        clear()
        @Suppress("CAST_NEVER_SUCCEEDS")
        val data = (token as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return
        val value = CFBridgingRetain(data)
        try {
            val status = withQuery(
                kSecValueData to value,
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            ) { SecItemAdd(it, null) }
            check(status == errSecSuccess) { "Keychain save failed: $status" }
        } finally {
            CFRelease(value)
        }
    }

    override fun clear() {
        withQuery { SecItemDelete(it) }
    }

    /** Runs [block] with this item's query, plus [extra] attributes. */
    private fun <T> withQuery(vararg extra: Pair<CFStringRef?, CFTypeRef?>, block: (CFDictionaryRef?) -> T): T {
        val service = CFBridgingRetain(SERVICE)
        val account = CFBridgingRetain(ACCOUNT)
        val query = CFDictionaryCreateMutable(
            null,
            0,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, service)
            CFDictionaryAddValue(query, kSecAttrAccount, account)
            extra.forEach { (key, value) -> CFDictionaryAddValue(query, key, value) }
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(service)
            CFRelease(account)
        }
    }
}

@Composable
internal actual fun rememberAuthSheet(): AuthSheet = WebAuthenticationSheet

/** `ASWebAuthenticationSession`, sharing Safari's cookies so an existing mobius.you sign-in is reused. */
private object WebAuthenticationSheet : AuthSheet {
    /** The running session and its presentation context, which nothing else keeps alive. */
    private var active: Pair<ASWebAuthenticationSession, NSObject>? = null

    override suspend fun open(url: String): String? = suspendCancellableCoroutine { continuation ->
        active?.first?.cancel()
        val authorizeUrl = NSURL.URLWithString(url)
            ?: return@suspendCancellableCoroutine continuation.resumeWithException(AuthSheetException("Bad URL"))
        lateinit var session: ASWebAuthenticationSession
        session = ASWebAuthenticationSession(authorizeUrl, AUTH_CALLBACK_SCHEME) { callback, error ->
            if (active?.first === session) active = null
            if (!continuation.isActive) return@ASWebAuthenticationSession
            when {
                callback != null -> continuation.resume(callback.absoluteString)

                error?.domain == ASWebAuthenticationSessionErrorDomain &&
                    error?.code == ASWebAuthenticationSessionErrorCodeCanceledLogin -> continuation.resume(null)

                else -> continuation.resumeWithException(AuthSheetException("Sign-in sheet failed"))
            }
        }
        val context = PresentationContext()
        session.presentationContextProvider = context
        session.prefersEphemeralWebBrowserSession = false
        active = session to context
        continuation.invokeOnCancellation { session.cancel() }
        if (!session.start()) {
            active = null
            continuation.resumeWithException(AuthSheetException("Sign-in sheet didn't start"))
        }
    }
}

private class PresentationContext :
    NSObject(),
    ASWebAuthenticationPresentationContextProvidingProtocol {
    override fun presentationAnchorForWebAuthenticationSession(
        session: ASWebAuthenticationSession,
    ): ASPresentationAnchor = UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows.filterIsInstance<UIWindow>() }
        .firstOrNull { it.isKeyWindow() } ?: UIWindow()
}
