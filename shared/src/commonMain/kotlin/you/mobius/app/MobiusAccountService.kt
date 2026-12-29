package you.mobius.app

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Whether opening a workspace first signs the web view in to mobius.you with a one-time link
 * ([MobiusAccountService.webSession]), so the workspace doesn't ask to sign in again.
 */
const val WEB_SESSION_HANDOFF = true

/**
 * A page for the web view to open, with [headers] sent when it is first loaded, not again when the
 * page is reopened later (a one-time code in them is used up by then).
 */
data class FirstPage(val url: String, val headers: Map<String, String> = emptyMap())

@Serializable
data class AccountProfile(val id: String = "", val email: String = "", val name: String = "")

@Serializable
data class Workspace(
    val id: String,
    val name: String,
    val url: String,
    val status: String = STATUS_RUNNING,
    val kind: String = "owned",
) {
    /** Not one that someone else shared with the user: only its owner installs apps in it. */
    val isOwn: Boolean get() = kind != KIND_SHARED
}

const val STATUS_RUNNING = "running"
private const val KIND_SHARED = "shared"

@Serializable
data class DeviceInfo(val name: String, val platform: String)

/** A signed-in session from [MobiusAccountService.exchange]. */
class AccountSession(val token: String, val account: AccountProfile)

/** Why a call to mobius.you failed. Messages never include tokens, codes or verifiers. */
sealed class AccountException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The token was rejected (HTTP 401): the user is signed out. */
    class Unauthorized : AccountException("Unauthorized")

    class Network(cause: Throwable? = null) : AccountException("Network error", cause)

    /** Any other error answer, with the server's `{"error", "message"}` when it sent one. */
    class Server(val code: String?, val serverMessage: String?) : AccountException("Server error: $code")
}

/** The mobius.you account API used to sign in from the app; see [HttpMobiusAccountService]. */
interface MobiusAccountService {
    /**
     * The page to open in the auth sheet; it redirects to [MobiusEnvironment.authRedirectUri]. With
     * [forceLogin] it shows the login page even when the browser is already signed in to mobius.you, so
     * another account can be used.
     */
    fun authorizeUrl(codeChallenge: String, state: String, forceLogin: Boolean = false): String

    /**
     * The page to open in the auth sheet to delete the account. It has the user sign in again and confirm,
     * deletes the account, and redirects to [MobiusEnvironment.authRedirectUri] with
     * `result=account_deleted` and [state] (or `error=access_denied` if the user backs out).
     */
    fun deleteAccountUrl(state: String): String

    suspend fun exchange(code: String, codeVerifier: String, device: DeviceInfo): AccountSession

    suspend fun workspaces(token: String): List<Workspace>

    /**
     * A one-time mobius.you page that signs the web view in to the account of [token] and then opens
     * [returnTo], a page of one of the account's workspaces. Its code travels in a request header,
     * never in the link, so no other site can send a browser through it.
     */
    suspend fun webSession(token: String, returnTo: String): FirstPage

    suspend fun revoke(token: String)
}

private val AccountJson = Json {
    ignoreUnknownKeys = true
    // TokenRequest's fixed fields are defaults, and must still be sent.
    encodeDefaults = true
    explicitNulls = false
}

private const val REQUEST_TIMEOUT_MILLIS = 30_000L

/** A redirect on these calls means the wrong host, so it fails as `http_3xx` instead of being followed. */
internal fun HttpClientConfig<*>.accountClientDefaults() {
    followRedirects = false
    install(HttpTimeout) { requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS }
}

class HttpMobiusAccountService(
    private val environment: MobiusEnvironment = MobiusEnvironment.current,
    private val client: HttpClient = HttpClient { accountClientDefaults() },
) : MobiusAccountService {
    private val baseUrl = environment.baseUrl.trimEnd('/')

    override fun authorizeUrl(codeChallenge: String, state: String, forceLogin: Boolean): String =
        URLBuilder(baseUrl).apply {
            appendPathSegments("app", "v1", "authorize")
            parameters.append("response_type", "code")
            parameters.append("client_id", environment.clientId)
            parameters.append("redirect_uri", environment.authRedirectUri)
            parameters.append("code_challenge", codeChallenge)
            parameters.append("code_challenge_method", "S256")
            parameters.append("state", state)
            if (forceLogin) parameters.append("prompt", "login")
        }.buildString()

    override fun deleteAccountUrl(state: String): String = URLBuilder(baseUrl).apply {
        appendPathSegments("app", "v1", "delete-account")
        parameters.append("client_id", environment.clientId)
        parameters.append("redirect_uri", environment.authRedirectUri)
        parameters.append("state", state)
    }.buildString()

    override suspend fun exchange(code: String, codeVerifier: String, device: DeviceInfo): AccountSession {
        val body = TokenRequest(
            code = code,
            codeVerifier = codeVerifier,
            device = device,
            clientId = environment.clientId,
            redirectUri = environment.authRedirectUri,
        )
        val response = call { client.post("$baseUrl/app/v1/token") { setBody(json(body)) } }
        return decode<TokenResponse>(response).let { AccountSession(it.token, it.account) }
    }

    override suspend fun workspaces(token: String): List<Workspace> {
        val response = call { client.get("$baseUrl/api/app/v1/workspaces") { bearerAuth(token) } }
        return decode<WorkspacesResponse>(response).workspaces
    }

    override suspend fun webSession(token: String, returnTo: String): FirstPage {
        val response = call {
            client.post("$baseUrl/app/v1/web-session") {
                bearerAuth(token)
                setBody(json(WebSessionRequest(returnTo)))
            }
        }
        val handoff = decode<WebSessionResponse>(response)
        return FirstPage(handoff.url, handoff.headers)
    }

    override suspend fun revoke(token: String) {
        call { client.post("$baseUrl/app/v1/revoke") { setBody(json(RevokeRequest(token))) } }
    }

    private inline fun <reified T> json(value: T) =
        TextContent(AccountJson.encodeToString(value), ContentType.Application.Json)

    /** Runs the request; network failures and error answers become [AccountException]s. */
    private suspend fun call(request: suspend () -> HttpResponse): HttpResponse {
        val response = try {
            request()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AccountException.Network(e)
        }
        if (response.status == HttpStatusCode.Unauthorized) throw AccountException.Unauthorized()
        if (!response.status.isSuccess()) {
            val error = runCatching { AccountJson.decodeFromString<ErrorResponse>(response.bodyAsText()) }.getOrNull()
            throw AccountException.Server(error?.error ?: "http_${response.status.value}", error?.message)
        }
        return response
    }

    private suspend inline fun <reified T> decode(response: HttpResponse): T {
        val text = try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AccountException.Network(e)
        }
        return try {
            AccountJson.decodeFromString<T>(text)
        } catch (_: SerializationException) {
            throw AccountException.Server("invalid_response", null)
        } catch (_: IllegalArgumentException) {
            throw AccountException.Server("invalid_response", null)
        }
    }
}

@Serializable
private class TokenRequest(
    val code: String,
    @SerialName("code_verifier") val codeVerifier: String,
    val device: DeviceInfo,
    @SerialName("grant_type") val grantType: String = "authorization_code",
    @SerialName("client_id") val clientId: String,
    @SerialName("redirect_uri") val redirectUri: String,
)

@Serializable
private class TokenResponse(val token: String, val account: AccountProfile = AccountProfile())

@Serializable
private class WorkspacesResponse(val workspaces: List<Workspace> = emptyList())

@Serializable
private class WebSessionRequest(@SerialName("return_to") val returnTo: String)

@Serializable
private class WebSessionResponse(val url: String, val headers: Map<String, String> = emptyMap())

@Serializable
private class RevokeRequest(val token: String)

@Serializable
private class ErrorResponse(val error: String? = null, val message: String? = null)
