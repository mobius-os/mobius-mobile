package you.mobius.app

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Why the app doesn't open a workspace, from what its Möbius says in `/api/health`; see [WorkspaceChecker]. */
sealed interface WorkspaceRefusal {
    /** The Möbius signs in with another mobius.you, [issuer] (e.g. `https://www.mobius.you`). */
    data class OtherIssuer(val issuer: String) : WorkspaceRefusal

    /** The Möbius has no mobius.you sign-in: none set up, or an environment switch still under way. */
    data object NoIssuer : WorkspaceRefusal

    /** `/api/health` didn't answer, or not with JSON: the Möbius may be restarting. */
    data object Unreachable : WorkspaceRefusal
}

private val HealthJson = Json { ignoreUnknownKeys = true }

@Serializable
private class Health(val issuer: String? = null)

/** Long enough for a slow network, short enough not to keep the workspace waiting for long. */
private const val HEALTH_TIMEOUT_MILLIS = 10_000L

/**
 * Asks a workspace's Möbius which mobius.you it signs in with (`GET /api/health`, `issuer`), and
 * allows it only when that's the [MobiusEnvironment.requiredIssuer]. The staging app so never opens
 * a developer's Möbius while it's switched to production: what doesn't say it's on staging, can't
 * be reached or doesn't say at all, it doesn't open. Without a required issuer (the production app)
 * every workspace is allowed, without a request.
 */
class WorkspaceChecker(
    private val environment: MobiusEnvironment = MobiusEnvironment.current,
    private val client: HttpClient = HttpClient {
        // A redirect is the wrong place to ask: unreachable, rather than followed.
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = HEALTH_TIMEOUT_MILLIS }
    },
) {
    /** Whether [check] asks the workspace at all; without, the app needn't wait for it. */
    val needed: Boolean get() = environment.requiredIssuer != null

    /** Null when the app may open [workspace]; otherwise why not. */
    suspend fun check(workspace: String): WorkspaceRefusal? {
        val required = environment.requiredIssuer ?: return null
        val origin = originOf(workspace) ?: return WorkspaceRefusal.Unreachable
        val health = try {
            val response = client.get("$origin/api/health")
            if (!response.status.isSuccess()) return WorkspaceRefusal.Unreachable
            HealthJson.decodeFromString<Health>(response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return WorkspaceRefusal.Unreachable
        }
        val issuer = health.issuer?.takeIf { it.isNotBlank() } ?: return WorkspaceRefusal.NoIssuer
        return if (sameIssuer(issuer, required)) null else WorkspaceRefusal.OtherIssuer(issuer)
    }
}

/** The same mobius.you, also with a trailing slash or in other case. */
private fun sameIssuer(a: String, b: String) = a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)
