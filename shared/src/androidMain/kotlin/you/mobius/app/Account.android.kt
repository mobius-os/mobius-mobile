package you.mobius.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val random = SecureRandom()

internal actual fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

internal actual fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

internal actual fun deviceInfo() = DeviceInfo(name = Build.MODEL, platform = "android")

@Composable
internal actual fun isDebugBuild(): Boolean =
    (LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

@Composable
internal actual fun rememberTokenStore(): TokenStore {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        KeystoreTokenStore(context.getSharedPreferences("mobius_account", Context.MODE_PRIVATE))
    }
}

private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "mobius_account_token"
private const val TOKEN_KEY = "token"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_TAG_BITS = 128

/** The token, encrypted with an AES key that never leaves the Android Keystore. */
private class KeystoreTokenStore(private val prefs: SharedPreferences) : TokenStore {
    override fun load(): String? {
        val saved = prefs.getString(TOKEN_KEY, null) ?: return null
        return try {
            val (iv, encrypted) = saved.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(encrypted).decodeToString()
        } catch (_: GeneralSecurityException) {
            // E.g. restored from a backup onto another device, without the key: sign in again.
            clear()
            null
        } catch (_: IllegalArgumentException) {
            clear()
            null
        }
    }

    override fun save(token: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(token.encodeToByteArray())
        prefs.edit {
            putString(
                TOKEN_KEY,
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                    Base64.encodeToString(encrypted, Base64.NO_WRAP),
            )
        }
    }

    override fun clear() {
        prefs.edit { remove(TOKEN_KEY) }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }
}

/**
 * Passes the sign-in redirect ([AUTH_REDIRECT_URI]) from the activity to the waiting sign-in.
 * The activity calls [handle] with its launch intent and with each new intent.
 */
object AuthRedirects {
    internal var pending: CompletableDeferred<String?>? = null

    /** Returns whether [intent] was a sign-in redirect; one that no sign-in is waiting for is dropped. */
    fun handle(intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != AUTH_CALLBACK_SCHEME || uri.host != "auth" || uri.path != "/callback") return false
        pending?.complete(uri.toString())
        pending = null
        return true
    }
}

@Composable
internal actual fun rememberAuthSheet(): AuthSheet {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(context, lifecycle) { CustomTabsAuthSheet(context, lifecycle) }
}

private class CustomTabsAuthSheet(private val context: Context, private val lifecycle: Lifecycle) : AuthSheet {
    override suspend fun open(url: String): String? {
        val redirect = CompletableDeferred<String?>()
        AuthRedirects.pending?.complete(null)
        AuthRedirects.pending = redirect
        try {
            try {
                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url.toUri())
            } catch (_: ActivityNotFoundException) {
                throw AuthSheetException("No browser")
            }
            return coroutineScope {
                // Custom Tabs doesn't say when it's closed. The redirect comes through onNewIntent,
                // which runs before onResume, so being back in the app without it means cancelled.
                val cancelled = launch {
                    lifecycle.currentStateFlow
                        .dropWhile { it.isAtLeast(Lifecycle.State.RESUMED) }
                        .first { it.isAtLeast(Lifecycle.State.RESUMED) }
                    redirect.complete(null)
                }
                redirect.await().also { cancelled.cancel() }
            }
        } finally {
            if (AuthRedirects.pending === redirect) AuthRedirects.pending = null
        }
    }
}
