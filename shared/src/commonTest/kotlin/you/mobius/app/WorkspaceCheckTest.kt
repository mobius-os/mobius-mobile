package you.mobius.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class WorkspaceCheckTest {
    private val requested = mutableListOf<String>()

    private fun staging(status: HttpStatusCode = HttpStatusCode.OK, body: String = "") = WorkspaceChecker(
        MobiusEnvironment.Staging,
        HttpClient(
            MockEngine { request ->
                requested += request.url.toString()
                if (status == HttpStatusCode.OK) {
                    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                } else {
                    respondError(status, body)
                }
            },
        ),
    )

    private fun health(issuer: String?) =
        """{"status":"ok","target":"mobius","build_sha":"e328e09","issuer":${issuer?.let { "\"$it\"" } ?: "null"}}"""

    @Test
    fun aMobiusOnStagingOpensInTheStagingApp() = runTest {
        val checker = staging(body = health("https://staging.mobius.you"))
        assertNull(checker.check("https://dev.example.app/sites/abc/?x=1"))
        assertEquals(listOf("https://dev.example.app/api/health"), requested)
    }

    @Test
    fun theIssuerMatchesWithATrailingSlashOrInOtherCase() = runTest {
        assertNull(staging(body = health("https://Staging.Mobius.You/")).check("https://dev.example.app/"))
    }

    @Test
    fun aMobiusOnProductionDoesNotOpenInTheStagingApp() = runTest {
        assertEquals(
            WorkspaceRefusal.OtherIssuer("https://www.mobius.you"),
            staging(body = health("https://www.mobius.you")).check("https://dev.example.app/"),
        )
    }

    @Test
    fun aMobiusThatDoesNotSayDoesNotOpen() = runTest {
        assertEquals(WorkspaceRefusal.NoIssuer, staging(body = health(null)).check("https://dev.example.app/"))
        // A Möbius from before issuers were reported.
        assertEquals(WorkspaceRefusal.NoIssuer, staging(body = """{"status":"ok"}""").check("https://dev.example.app/"))
        assertEquals(WorkspaceRefusal.NoIssuer, staging(body = health("")).check("https://dev.example.app/"))
    }

    @Test
    fun aMobiusThatCannotBeAskedDoesNotOpen() = runTest {
        assertEquals(WorkspaceRefusal.Unreachable, staging(HttpStatusCode.BadGateway).check("https://dev.example.app/"))
        assertEquals(WorkspaceRefusal.Unreachable, staging(body = "<html>").check("https://dev.example.app/"))
        assertEquals(WorkspaceRefusal.Unreachable, staging(body = "not a url").check("not a url"))
        val offline = WorkspaceChecker(MobiusEnvironment.Staging, HttpClient(MockEngine { error("offline") }))
        assertEquals(WorkspaceRefusal.Unreachable, offline.check("https://dev.example.app/"))
    }

    @Test
    fun aRedirectIsNotFollowed() = runTest {
        val checker = WorkspaceChecker(
            MobiusEnvironment.Staging,
            HttpClient(
                MockEngine { request ->
                    requested += request.url.toString()
                    respond(
                        "",
                        HttpStatusCode.Found,
                        headersOf(HttpHeaders.Location, "https://elsewhere.example/api/health"),
                    )
                },
            ) { followRedirects = false },
        )
        assertEquals(WorkspaceRefusal.Unreachable, checker.check("https://dev.example.app/"))
        assertEquals(1, requested.size)
    }

    @Test
    fun theProductionAppOpensAnyWorkspaceWithoutAsking() = runTest {
        val checker = WorkspaceChecker(MobiusEnvironment.Production, HttpClient(MockEngine { error("not asked") }))
        assertFalse(checker.needed)
        assertNull(checker.check("https://dev.example.app/"))
        assertTrue(WorkspaceChecker(MobiusEnvironment.Staging).needed)
    }
}
