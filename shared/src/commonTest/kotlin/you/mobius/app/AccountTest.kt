package you.mobius.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class AccountTest {
    private class MemoryStore : KeyValueStore {
        val values = mutableMapOf<String, String>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    private class MemoryTokenStore(var token: String? = null) : TokenStore {
        override fun load() = token
        override fun save(token: String) {
            this.token = token
        }
        override fun clear() {
            token = null
        }
    }

    /** What the app has stored for a signed-in account, next to its token. */
    private fun signedInStore() = MemoryStore().apply { putString("account_id", "acc_1") }

    private val device = DeviceInfo("Test phone", "android")
    private val redirectUri = MobiusEnvironment.Production.authRedirectUri

    // PKCE and state

    @Test
    fun codeChallengeMatchesRfc7636Example() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun pkceRequestHasValidRandomVerifierAndState() {
        val first = PkceRequest.create()
        val second = PkceRequest.create()
        assertTrue(isValidVerifier(first.verifier), first.verifier.length.toString())
        assertEquals(codeChallenge(first.verifier), first.challenge)
        assertTrue(first.state.length >= 32)
        assertTrue(first.state.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertNotEquals(first.verifier, second.verifier)
        assertNotEquals(first.state, second.state)
    }

    @Test
    fun isValidVerifierChecksLengthAndCharacters() {
        assertTrue(isValidVerifier("a".repeat(43)))
        assertTrue(isValidVerifier("A-._~z9".repeat(18) + "ab"))
        assertFalse(isValidVerifier("a".repeat(42)))
        assertFalse(isValidVerifier("a".repeat(129)))
        assertFalse(isValidVerifier("a".repeat(42) + "+"))
    }

    @Test
    fun secureRandomBytesDiffer() {
        assertEquals(32, secureRandomBytes(32).size)
        assertFalse(secureRandomBytes(32).contentEquals(secureRandomBytes(32)))
    }

    // Redirect parsing

    @Test
    fun parseAuthRedirectReturnsCode() {
        val redirect = parseAuthRedirect("you.mobius.app://auth/callback?code=abc%2B1&state=s1", "s1")
        assertEquals("abc+1", assertIs<AuthRedirect.Code>(redirect).code)
    }

    @Test
    fun parseAuthRedirectReturnsError() {
        val redirect = parseAuthRedirect("you.mobius.app://auth/callback?error=access_denied&state=s1", "s1")
        assertEquals("access_denied", assertIs<AuthRedirect.Error>(redirect).error)
    }

    @Test
    fun parseAuthRedirectRejectsWrongOrMissingState() {
        assertEquals(AuthRedirect.StateMismatch, parseAuthRedirect("$redirectUri?code=abc&state=other", "s1"))
        assertEquals(AuthRedirect.StateMismatch, parseAuthRedirect("$redirectUri?code=abc", "s1"))
        // A wrong state wins over an error, which could be forged too.
        assertEquals(
            AuthRedirect.StateMismatch,
            parseAuthRedirect("$redirectUri?error=access_denied&state=x", "s1"),
        )
    }

    @Test
    fun parseAuthRedirectRejectsMissingCode() {
        assertEquals(AuthRedirect.MissingCode, parseAuthRedirect("$redirectUri?state=s1", "s1"))
        assertEquals(AuthRedirect.MissingCode, parseAuthRedirect("$redirectUri?code=&state=s1", "s1"))
    }

    @Test
    fun parseAuthRedirectRejectsOtherAddresses() {
        assertEquals(AuthRedirect.NotCallback, parseAuthRedirect("you.mobius.app://other?code=a&state=s1", "s1"))
        assertEquals(AuthRedirect.NotCallback, parseAuthRedirect("https://evil.example/callback?code=a&state=s1", "s1"))
    }

    // Sign-in

    @Test
    fun authorizeUrlHasPkceParameters() {
        val url = Url(HttpMobiusAccountService().authorizeUrl("challenge", "state1"))
        assertEquals("www.mobius.you", url.host)
        assertEquals("/app/v1/authorize", url.encodedPath)
        assertEquals("code", url.parameters["response_type"])
        assertEquals("mobius-mobile", url.parameters["client_id"])
        assertEquals(redirectUri, url.parameters["redirect_uri"])
        assertEquals("challenge", url.parameters["code_challenge"])
        assertEquals("S256", url.parameters["code_challenge_method"])
        assertEquals("state1", url.parameters["state"])
        assertNull(url.parameters["prompt"])
    }

    @Test
    fun stagingSignsInOnStagingAndOnlyTakesItsOwnRedirect() {
        val url = Url(HttpMobiusAccountService(MobiusEnvironment.Staging).authorizeUrl("challenge", "state1"))
        assertEquals("staging.mobius.you", url.host)
        assertEquals("you.mobius.app.staging://auth/callback", url.parameters["redirect_uri"])

        MobiusEnvironment.current = MobiusEnvironment.Staging
        try {
            assertIs<AuthRedirect.Code>(
                parseAuthRedirect("you.mobius.app.staging://auth/callback?code=c&state=s1", "s1"),
            )
            // The production app's redirect is not this app's.
            assertEquals(AuthRedirect.NotCallback, parseAuthRedirect("$redirectUri?code=c&state=s1", "s1"))
        } finally {
            MobiusEnvironment.current = MobiusEnvironment.Production
        }
    }

    @Test
    fun authorizeUrlForcesLoginForAnotherAccount() {
        val url = Url(HttpMobiusAccountService().authorizeUrl("challenge", "state1", forceLogin = true))
        assertEquals("login", url.parameters["prompt"])
    }

    @Test
    fun signInWithFakeServerStoresTokenAndProfile() = runTest {
        val tokens = MemoryTokenStore()
        val store = MemoryStore()
        val account = Account(FakeMobiusAccountService({ FakeServerConfig() }, latencyMillis = 0), tokens, store)
        val sheet = FakeAuthSheet()
        val result = coroutineScope {
            val signIn = async { account.signIn(sheet, device) }
            yield()
            sheet.request!!.complete(FakeAuthAnswer.Approve)
            signIn.await()
        }
        assertEquals(SignInResult.Success, result)
        assertEquals("fake-token", tokens.token)
        assertEquals("test@example.com", assertIs<AccountState.SignedIn>(account.state.value).profile.email)
    }

    @Test
    fun signInEndsCancelledDeniedOrFailedWithoutToken() = runTest {
        val answers = mapOf<AuthSheet, (SignInResult) -> Unit>(
            AuthSheet { null } to { assertEquals(SignInResult.Cancelled, it) },
            AuthSheet { "$redirectUri?code=x&state=forged" } to { assertIs<SignInResult.Failed>(it) },
            AuthSheet { throw AuthSheetException("No browser") } to { assertIs<SignInResult.Failed>(it) },
        )
        answers.forEach { (sheet, check) ->
            val tokens = MemoryTokenStore()
            val account = Account(FakeMobiusAccountService({ FakeServerConfig() }, 0), tokens, MemoryStore())
            check(account.signIn(sheet, device))
            assertNull(tokens.token)
            assertIs<AccountState.SignedOut>(account.state.value)
        }
    }

    @Test
    fun signInNetworkErrorGivesMessage() = runTest {
        val service = FakeMobiusAccountService({ FakeServerConfig(failure = FakeFailure.SignInNetwork) }, 0)
        val account = Account(service, MemoryTokenStore(), MemoryStore())
        val sheet = AuthSheet { url -> "$redirectUri?code=fake-code&state=${Url(url).parameters["state"]}" }
        val result = assertIs<SignInResult.Failed>(account.signIn(sheet, device))
        assertEquals(AccountError.Network, result.error)
    }

    // Workspaces and 401

    private fun httpService(status: HttpStatusCode, body: String = "") = HttpMobiusAccountService(
        client = HttpClient(
            MockEngine { request ->
                assertEquals("Bearer saved-token", request.headers[HttpHeaders.Authorization])
                if (status.value == 200) {
                    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                } else {
                    respondError(status, body)
                }
            },
        ),
    )

    @Test
    fun workspacesAreParsed() = runTest {
        val body = """{"workspaces":[{"id":"mob_1","name":"Acme","url":"https://acme.example","status":"stopped",""" +
            """"extra":1}]}"""
        val store = signedInStore()
        val account = Account(httpService(HttpStatusCode.OK, body), MemoryTokenStore("saved-token"), store)
        val result = assertIs<WorkspacesResult.Loaded>(account.loadWorkspaces())
        assertEquals(listOf(Workspace("mob_1", "Acme", "https://acme.example", "stopped")), result.workspaces)
        assertEquals(listOf("https://acme.example"), account.workspaceUrls)
    }

    @Test
    fun unauthorizedDeletesTokenAndSignsOutWithMessage() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val store = signedInStore().apply {
            putString("account_email", "a@example.com")
            putString("account_workspace_urls", "https://acme.example")
        }
        val account = Account(httpService(HttpStatusCode.Unauthorized), tokens, store)
        assertIs<AccountState.SignedIn>(account.state.value)

        assertEquals(WorkspacesResult.SignedOut, account.loadWorkspaces())
        assertNull(tokens.token)
        assertEquals(AccountState.SignedOut(SignOutReason.SessionExpired), account.state.value)
        assertEquals(emptyList(), account.workspaceUrls)
        assertEquals("", store.getString("account_email"))
        // Next launch starts signed out.
        assertEquals(AccountState.SignedOut(), Account(httpService(HttpStatusCode.OK), tokens, store).state.value)
    }

    @Test
    fun serverErrorKeepsSessionAndUsesServerMessage() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val body = """{"error":"unavailable","message":"Down for maintenance."}"""
        val account = Account(httpService(HttpStatusCode.ServiceUnavailable, body), tokens, signedInStore())
        assertEquals(WorkspacesResult.Failed(AccountError.Server("Down for maintenance.")), account.loadWorkspaces())
        assertEquals("saved-token", tokens.token)
    }

    @Test
    fun signOutDeletesTokenEvenWhenRevokeFails() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val service = HttpMobiusAccountService(client = HttpClient(MockEngine { error("offline") }))
        val account = Account(service, tokens, signedInStore())
        account.signOut()
        assertNull(tokens.token)
        assertEquals(AccountState.SignedOut(), account.state.value)
    }

    // Push after signing out

    /** A workspace page registers for push and gets [token]. */
    private fun registerForPush(token: String) {
        PushBridge.registrationHandler = { PushBridge.registrationFinished(token) }
        PushBridge.requestRegistration {}
        PushBridge.registrationHandler = null
    }

    /** [PushBridge] is shared by all tests: leaves nothing to be done for the next one. */
    private fun resetPush() {
        if (PushBridge.tokenDeletionPending) PushBridge.tokenDeletionFinished(true)
        PushBridge.tokenDeletionHandler = null
        PushBridge.registrationHandler = null
    }

    @Test
    fun signOutOfflineDeletesThePushTokenLater() = runTest {
        val store = signedInStore()
        PushBridge.restoreTokenDeletion(store)
        registerForPush("push-token")
        var deletions = 0
        PushBridge.tokenDeletionHandler = { deletions++ }
        try {
            val service = HttpMobiusAccountService(client = HttpClient(MockEngine { error("offline") }))
            val account = Account(service, MemoryTokenStore("saved-token"), store)
            account.signOut()
            // Signed out already, although the deletion hasn't answered.
            assertEquals(AccountState.SignedOut(), account.state.value)
            assertNull(PushBridge.token.value)
            assertEquals(1, deletions)

            PushBridge.tokenDeletionFinished(false)
            assertTrue(PushBridge.tokenDeletionPending)
            assertEquals("true", store.getString("push_token_deletion"))

            PushBridge.retryTokenDeletion()
            PushBridge.tokenDeletionFinished(true)
            assertEquals(2, deletions)
            assertFalse(PushBridge.tokenDeletionPending)
            assertNull(store.getString("push_token_deletion"))
        } finally {
            resetPush()
        }
    }

    @Test
    fun nextAccountRegistersForPushOnlyAfterTheEarlierTokenIsDeleted() {
        val calls = mutableListOf<String>()
        val results = mutableListOf<String?>()
        PushBridge.tokenDeletionHandler = { calls += "delete" }
        PushBridge.registrationHandler = { calls += "register" }
        try {
            // The app was closed with the deletion still to be done.
            PushBridge.restoreTokenDeletion(MemoryStore().apply { putString("push_token_deletion", "true") })

            PushBridge.requestRegistration { results += it }
            PushBridge.tokenDeletionFinished(false)
            assertEquals(listOf("delete"), calls)
            assertEquals(listOf<String?>(null), results)

            PushBridge.requestRegistration { results += it }
            PushBridge.tokenDeletionFinished(true)
            assertEquals(listOf("delete", "delete", "register"), calls)
            PushBridge.registrationFinished("new-token")
            assertEquals("new-token", results.last())

            // Nothing is left that could delete the new account's token.
            PushBridge.retryTokenDeletion()
            assertEquals(3, calls.size)
            assertEquals("new-token", PushBridge.token.value)
        } finally {
            resetPush()
        }
    }

    @Test
    fun pushRegistrationOfASignedOutAccountDoesNotAnswerTheNextOne() {
        // The earlier account's registration ends late, with a token or without.
        listOf("late-token", null).forEach { late ->
            val calls = mutableListOf<String>()
            val earlier = mutableListOf<String?>()
            val next = mutableListOf<String?>()
            PushBridge.registrationHandler = { calls += "register" }
            PushBridge.tokenDeletionHandler = { calls += "delete" }
            try {
                PushBridge.requestRegistration { earlier += it }
                PushBridge.deleteToken()
                assertEquals(listOf<String?>(null), earlier)
                assertTrue(PushBridge.tokenDeletionPending)

                // The next account waits for the earlier registration, then for the deletion.
                PushBridge.requestRegistration { next += it }
                assertEquals(listOf("register"), calls)
                PushBridge.registrationFinished(late)
                assertEquals(listOf("register", "delete"), calls)
                PushBridge.tokenDeletionFinished(true)
                assertEquals(listOf("register", "delete", "register"), calls)
                assertEquals(emptyList(), next)
                assertNull(PushBridge.token.value)

                PushBridge.registrationFinished("new-token")
                assertEquals(listOf<String?>("new-token"), next)
                assertEquals(listOf<String?>(null), earlier)
                assertEquals("new-token", PushBridge.token.value)
            } finally {
                resetPush()
            }
        }
    }

    @Test
    fun lastWorkspaceIsOnlyOneOfTheAccountsAndClearedOnSignOut() = runTest {
        val body = """{"workspaces":[{"id":"mob_1","name":"Acme","url":"https://acme.example"}]}"""
        val tokens = MemoryTokenStore("saved-token")
        val store = signedInStore()
        val account = Account(httpService(HttpStatusCode.OK, body), tokens, store)
        account.loadWorkspaces()
        account.lastWorkspace = "https://acme.example"
        assertEquals("https://acme.example", account.lastWorkspace)
        account.lastWorkspace = "https://other.example"
        assertNull(account.lastWorkspace)

        account.lastWorkspace = "https://acme.example"
        val rejected = Account(httpService(HttpStatusCode.Unauthorized), tokens, store)
        rejected.loadWorkspaces()
        assertNull(rejected.lastWorkspace)
        assertEquals("", store.getString("account_last_workspace"))
    }

    @Test
    fun redirectIsNotFollowed() = runTest {
        var requests = 0
        val client = HttpClient(
            MockEngine {
                requests++
                respond(
                    "",
                    HttpStatusCode.MovedPermanently,
                    headersOf(HttpHeaders.Location, "https://elsewhere.example/"),
                )
            },
        ) { accountClientDefaults() }
        val service = HttpMobiusAccountService(client = client)
        val account = Account(service, MemoryTokenStore("saved-token"), signedInStore())
        assertIs<WorkspacesResult.Failed>(account.loadWorkspaces())
        assertEquals(1, requests)
    }

    // Web session hand-off

    private fun webSessionService(status: HttpStatusCode, onRequest: (String) -> Unit = {}) = HttpMobiusAccountService(
        client = HttpClient(
            MockEngine { request ->
                // Signing out revokes the token.
                if (request.url.encodedPath == "/app/v1/revoke") return@MockEngine respond("")
                assertEquals(HttpMethod.Post, request.method)
                assertEquals("/app/v1/web-session", request.url.encodedPath)
                assertEquals("Bearer saved-token", request.headers[HttpHeaders.Authorization])
                onRequest((request.body as TextContent).text)
                if (status.value == 200) {
                    respond(
                        """{"url":"https://www.mobius.you/app/v1/web-session/consume",""" +
                            """"headers":{"Mobius-Web-Session-Code":"c1"},"expires_in":60}""",
                        status,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                } else {
                    respondError(status)
                }
            },
        ),
    )

    @Test
    fun webSessionIsOffWithoutTheFlag() {
        val account =
            Account(
                webSessionService(HttpStatusCode.OK),
                MemoryTokenStore("saved-token"),
                signedInStore(),
                webSessionHandoff = false,
            )
        assertFalse(account.needsWebSession("https://acme.example"))
    }

    @Test
    fun webSessionHandsOffUntilTheLinkIsUsed() = runTest {
        var body = ""
        val service = webSessionService(HttpStatusCode.OK) { body = it }
        val account = Account(service, MemoryTokenStore("saved-token"), signedInStore(), webSessionHandoff = true)
        assertTrue(account.needsWebSession("https://acme.example"))

        val first = account.webSessionPage("https://acme.example", "https://acme.example/chat/1")
        // The code goes in a header on the first load, never in the link.
        assertEquals(
            FirstPage("https://www.mobius.you/app/v1/web-session/consume", mapOf("Mobius-Web-Session-Code" to "c1")),
            first,
        )
        assertEquals("""{"return_to":"https://acme.example/chat/1"}""", body)
        // The link was issued but not used yet (offline, app closed): opening again asks for a new one.
        assertTrue(account.needsWebSession("https://acme.example"))

        account.webSessionDone("https://acme.example")
        assertFalse(account.needsWebSession("https://acme.example"))
        assertTrue(account.needsWebSession("https://other.example"))
    }

    @Test
    fun unusedWebSessionLinkIsAskedForAgainAfterRelaunch() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val store = signedInStore()
        val account = Account(webSessionService(HttpStatusCode.OK), tokens, store, webSessionHandoff = true)
        account.webSessionPage("https://acme.example", "https://acme.example")

        val relaunched = Account(webSessionService(HttpStatusCode.OK), tokens, store, webSessionHandoff = true)
        assertTrue(relaunched.needsWebSession("https://acme.example"))
    }

    @Test
    fun webSessionFailureOpensThePageAndTriesAgainNextTime() = runTest {
        val service = webSessionService(HttpStatusCode.ServiceUnavailable)
        val account = Account(service, MemoryTokenStore("saved-token"), signedInStore(), webSessionHandoff = true)
        assertEquals(
            FirstPage("https://acme.example"),
            account.webSessionPage("https://acme.example", "https://acme.example"),
        )
        assertTrue(account.needsWebSession("https://acme.example"))
        assertIs<AccountState.SignedIn>(account.state.value)
    }

    @Test
    fun webSessionUnauthorizedSignsOut() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val account = Account(webSessionService(HttpStatusCode.Unauthorized), tokens, signedInStore(), true)
        assertNull(account.webSessionPage("https://acme.example", "https://acme.example"))
        assertNull(tokens.token)
        assertEquals(AccountState.SignedOut(SignOutReason.SessionExpired), account.state.value)
        assertFalse(account.needsWebSession("https://acme.example"))
    }

    @Test
    fun webSessionIsNeededAgainAfterSigningOutAndIn() = runTest {
        val tokens = MemoryTokenStore("saved-token")
        val store = signedInStore()
        val account = Account(webSessionService(HttpStatusCode.OK), tokens, store, webSessionHandoff = true)
        account.webSessionPage("https://acme.example", "https://acme.example")
        account.webSessionDone("https://acme.example")
        account.signOut()

        tokens.token = "saved-token"
        store.putString("account_id", "acc_1")
        val next = Account(webSessionService(HttpStatusCode.OK), tokens, store, webSessionHandoff = true)
        assertTrue(next.needsWebSession("https://acme.example"))
    }

    // Deleting the account

    @Test
    fun deleteAccountUrlFollowsTheServerContract() {
        val url = Url(HttpMobiusAccountService().deleteAccountUrl("state1"))
        assertEquals("https", url.protocol.name)
        assertEquals("www.mobius.you", url.host)
        assertEquals("/app/v1/delete-account", url.encodedPath)
        assertEquals("mobius-mobile", url.parameters["client_id"])
        assertEquals(redirectUri, url.parameters["redirect_uri"])
        assertEquals("state1", url.parameters["state"])
        assertEquals(setOf("client_id", "redirect_uri", "state"), url.parameters.names())
    }

    @Test
    fun parseAuthRedirectReturnsAccountDeletedOnlyForThisState() {
        assertEquals(
            AuthRedirect.AccountDeleted,
            parseAuthRedirect("$redirectUri?result=account_deleted&state=s1", "s1"),
        )
        assertEquals(
            AuthRedirect.StateMismatch,
            parseAuthRedirect("$redirectUri?result=account_deleted&state=other", "s1"),
        )
        assertEquals(AuthRedirect.MissingCode, parseAuthRedirect("$redirectUri?result=other&state=s1", "s1"))
    }

    // AI data sharing

    /** Signed in as the account [id], as after launching the app. */
    private fun consentAccount(store: MemoryStore, id: String = "acc_1", asksAiConsent: Boolean = true): Account {
        store.putString("account_id", id)
        return Account(
            // Not httpService: signing out sends the token in the body, not in the header it checks.
            HttpMobiusAccountService(client = HttpClient(MockEngine { respondError(HttpStatusCode.NoContent) })),
            MemoryTokenStore("saved-token"),
            store,
            asksAiConsent = asksAiConsent,
        )
    }

    private val Account.needsAiConsent get() = assertIs<AccountState.SignedIn>(state.value).needsAiConsent

    @Test
    fun aiConsentIsAskedOnceAndCanBeTakenBack() {
        val store = MemoryStore()
        val account = consentAccount(store)
        // Also someone who signed in before the app asked.
        assertTrue(account.needsAiConsent)

        account.agreeToAiSharing()
        assertFalse(account.needsAiConsent)
        assertFalse(consentAccount(store).needsAiConsent)

        account.withdrawAiConsent()
        assertTrue(account.needsAiConsent)
        assertTrue(consentAccount(store).needsAiConsent)
    }

    @Test
    fun aiConsentIsPerAccountAndOutlivesSigningOut() = runTest {
        val store = MemoryStore()
        val account = consentAccount(store)
        account.agreeToAiSharing()
        account.signOut()

        assertTrue(consentAccount(store, "acc_2").needsAiConsent)
        assertFalse(consentAccount(store, "acc_1").needsAiConsent)
    }

    @Test
    fun signingInAsksForAiConsent() = runTest {
        val account = Account(
            FakeMobiusAccountService({ FakeServerConfig() }, latencyMillis = 0),
            MemoryTokenStore(),
            MemoryStore(),
            asksAiConsent = true,
        )
        val sheet = FakeAuthSheet()
        coroutineScope {
            val signIn = async { account.signIn(sheet, device) }
            yield()
            sheet.request!!.complete(FakeAuthAnswer.Approve)
            signIn.await()
        }
        assertTrue(account.needsAiConsent)
    }

    @Test
    fun tokenLeftFromBeforeAReinstallStartsSignedOutSoConsentCanBeSaved() = runTest {
        // iOS keeps the token in the Keychain when the app is deleted, but nothing in its store.
        val tokens = MemoryTokenStore("saved-token")
        val account = Account(SlowService(), tokens, MemoryStore(), asksAiConsent = true)
        assertEquals(AccountState.SignedOut(), account.state.value)
        assertNull(tokens.token)

        assertEquals(SignInResult.Success, account.signIn(approvingSheet, device))
        assertTrue(account.needsAiConsent)
        account.agreeToAiSharing()
        assertFalse(account.needsAiConsent)
    }

    @Test
    fun aiConsentIsNotAskedWhereThePlatformDoesNotNeedIt() {
        assertFalse(consentAccount(MemoryStore(), asksAiConsent = false).needsAiConsent)
    }

    @Test
    fun openingAWorkspaceAlwaysAsksForMissingAiConsent() {
        val missing = AccountState.SignedIn(AccountProfile(), needsAiConsent = true)
        assertTrue(missing.asksAiConsent(opening = false, putOff = false))
        // "Not now" shows the workspace list, but opens nothing.
        assertFalse(missing.asksAiConsent(opening = false, putOff = true))
        assertTrue(missing.asksAiConsent(opening = true, putOff = true))

        val agreed = AccountState.SignedIn(AccountProfile(), needsAiConsent = false)
        assertFalse(agreed.asksAiConsent(opening = true, putOff = false))
    }

    /** A signed-in account with something in every place the app keeps per-account data. */
    private inner class DeletionFixture {
        val tokens = MemoryTokenStore("fake-token")
        val store = MemoryStore().apply {
            putString("account_id", "acc_fake")
            putString("account_name", "Test User")
            putString("account_email", "test@example.com")
            putString("account_workspace_urls", "https://acme.example")
            putString("account_last_workspace", "https://acme.example")
            putString("ai_consent_accounts_2", "acc_other\nacc_fake")
            putString("recent_files", "content://doc/1\treport.pdf\tapplication/pdf")
            putString("sharedFolders.ids", "f1")
            putString("sharedFolder.f1", "content://tree/1")
            putString("sharedFolderMode.f1", "edit")
        }
        var platformWipes = 0
        var server = FakeServerConfig()
        var clock = 1_000_000_000L
        val account = Account(
            FakeMobiusAccountService({ server }, latencyMillis = 0),
            tokens,
            store,
            localData = LocalAccountData { platformWipes++ },
            now = { clock },
        )
        val sheet = FakeAuthSheet()

        /**
         * Answers the delete page with [answer]. On approval the server deletes this account (it then
         * rejects the token), unless [deletes] says the user signed in there as someone else, or
         * the server can't be reached.
         */
        suspend fun delete(answer: FakeAuthAnswer, deletes: FakeFailure = FakeFailure.WorkspacesUnauthorized) =
            coroutineScope {
                val deletion = async { account.deleteAccount(sheet) }
                yield()
                assertTrue(sheet.deletingAccount)
                if (answer == FakeAuthAnswer.Approve) server = server.copy(failure = deletes)
                sheet.request!!.complete(answer)
                deletion.await()
            }

        fun assertSessionKept() {
            assertEquals("fake-token", tokens.token)
            assertEquals("test@example.com", assertIs<AccountState.SignedIn>(account.state.value).profile.email)
            assertEquals(listOf("https://acme.example"), account.workspaceUrls)
            assertEquals("https://acme.example", account.lastWorkspace)
            assertEquals("content://tree/1", store.getString("sharedFolder.f1"))
            assertTrue(store.getString("recent_files")!!.isNotEmpty())
            assertEquals(0, platformWipes)
            assertEquals("", store.getString("account_delete_pending").orEmpty())
        }

        /** The app stopped while the delete page was open (rotation, Android ending the process). */
        suspend fun interruptDeletion() = coroutineScope {
            val deletion = async { account.deleteAccount(sheet) }
            yield()
            assertTrue(sheet.deletingAccount)
            deletion.cancel()
        }

        /** The app as launched again, talking to a server that [rejects] or accepts the token. */
        fun relaunch(rejects: Boolean) = Account(
            FakeMobiusAccountService(
                { FakeServerConfig(failure = if (rejects) FakeFailure.WorkspacesUnauthorized else FakeFailure.None) },
                latencyMillis = 0,
            ),
            tokens,
            store,
            localData = LocalAccountData { platformWipes++ },
            now = { clock },
        )
    }

    @Test
    fun deletingTheAccountWipesTheSessionAndLocalData() = runTest {
        val fixture = DeletionFixture()
        var pushTokenDeletions = 0
        registerForPush("push-token")
        PushBridge.tokenDeletionHandler = {
            pushTokenDeletions++
            PushBridge.tokenDeletionFinished(true)
        }
        try {
            assertEquals(DeleteAccountResult.Deleted, fixture.delete(FakeAuthAnswer.Approve))
            with(fixture) {
                assertNull(tokens.token)
                assertEquals(AccountState.SignedOut(SignOutReason.AccountDeleted), account.state.value)
                assertEquals(emptyList(), account.workspaceUrls)
                assertNull(account.lastWorkspace)
                listOf("account_id", "account_name", "account_email", "account_workspace_urls").forEach {
                    assertEquals("", store.getString(it).orEmpty(), it)
                }
                assertEquals("acc_other", store.getString("ai_consent_accounts_2"))
                assertNull(store.getString("recent_files"))
                assertNull(store.getString("sharedFolders.ids"))
                assertNull(store.getString("sharedFolder.f1"))
                assertNull(store.getString("sharedFolderMode.f1"))
                assertEquals(1, platformWipes)
                // Next launch starts signed out.
                assertIs<AccountState.SignedOut>(
                    Account(
                        FakeMobiusAccountService({
                            FakeServerConfig()
                        }),
                        tokens,
                        store,
                    ).state.value,
                )
            }
            assertNull(PushBridge.token.value)
            assertEquals(1, pushTokenDeletions)
        } finally {
            PushBridge.tokenDeletionHandler = null
        }
    }

    @Test
    fun deletionInterruptedBeforeTheAnswerWipesAtTheNextRejectedSession() = runTest {
        val fixture = DeletionFixture()
        fixture.interruptDeletion()
        val account = fixture.relaunch(rejects = true)
        assertIs<AccountState.SignedIn>(account.state.value)
        assertTrue(account.deletionPending)

        assertEquals(WorkspacesResult.SignedOut, account.loadWorkspaces())
        assertEquals(AccountState.SignedOut(SignOutReason.AccountDeleted), account.state.value)
        assertNull(fixture.tokens.token)
        assertNull(fixture.store.getString("recent_files"))
        assertNull(fixture.store.getString("sharedFolder.f1"))
        assertEquals(1, fixture.platformWipes)
    }

    @Test
    fun deletionInterruptedButSessionStillWorksIsNotTakenForDeleted() = runTest {
        val fixture = DeletionFixture()
        fixture.interruptDeletion()
        // The account wasn't deleted: the server still takes the token.
        assertIs<WorkspacesResult.Loaded>(fixture.relaunch(rejects = false).loadWorkspaces())

        // So a later rejection is an ordinary expired session, and the local data stays.
        val account = fixture.relaunch(rejects = true)
        assertEquals(WorkspacesResult.SignedOut, account.loadWorkspaces())
        assertEquals(AccountState.SignedOut(SignOutReason.SessionExpired), account.state.value)
        assertEquals("content://tree/1", fixture.store.getString("sharedFolder.f1"))
        assertEquals(0, fixture.platformWipes)
    }

    @Test
    fun interruptedDeletionLongAgoIsAnOrdinaryExpiredSession() = runTest {
        val fixture = DeletionFixture()
        fixture.interruptDeletion()
        fixture.clock += 2 * 60 * 60 * 1000L
        val account = fixture.relaunch(rejects = true)
        assertFalse(account.deletionPending)

        assertEquals(WorkspacesResult.SignedOut, account.loadWorkspaces())
        assertEquals(AccountState.SignedOut(SignOutReason.SessionExpired), account.state.value)
        assertEquals("content://tree/1", fixture.store.getString("sharedFolder.f1"))
        assertEquals(0, fixture.platformWipes)
    }

    @Test
    fun anotherAccountDeletedOnThePageKeepsThisOne() = runTest {
        // The user signed in on the page as someone else: the server still takes this app's token.
        val fixture = DeletionFixture()
        assertEquals(
            DeleteAccountResult.Failed(AccountError.OtherAccountDeleted),
            fixture.delete(FakeAuthAnswer.Approve, deletes = FakeFailure.None),
        )
        fixture.assertSessionKept()
        assertFalse(fixture.account.deletionPending)
    }

    @Test
    fun deletionThatCantBeConfirmedOfflineWipesAtTheNextRejectedSession() = runTest {
        val fixture = DeletionFixture()
        assertEquals(
            DeleteAccountResult.Failed(AccountError.Network),
            fixture.delete(FakeAuthAnswer.Approve, deletes = FakeFailure.WorkspacesNetwork),
        )
        assertIs<AccountState.SignedIn>(fixture.account.state.value)
        assertTrue(fixture.account.deletionPending)

        fixture.server = FakeServerConfig(failure = FakeFailure.WorkspacesUnauthorized)
        assertEquals(WorkspacesResult.SignedOut, fixture.account.loadWorkspaces())
        assertEquals(AccountState.SignedOut(SignOutReason.AccountDeleted), fixture.account.state.value)
        assertEquals(1, fixture.platformWipes)
    }

    @Test
    fun deletionRedirectWithAnotherStateDoesNotWipe() = runTest {
        val fixture = DeletionFixture()
        assertEquals(
            DeleteAccountResult.Failed(AccountError.DeleteAccountFailed),
            fixture.delete(FakeAuthAnswer.WrongState),
        )
        fixture.assertSessionKept()
    }

    @Test
    fun closingTheDeletePageKeepsTheSession() = runTest {
        val fixture = DeletionFixture()
        assertEquals(DeleteAccountResult.Cancelled, fixture.delete(FakeAuthAnswer.Cancel))
        fixture.assertSessionKept()
    }

    @Test
    fun backingOutOnTheDeletePageKeepsTheSession() = runTest {
        val fixture = DeletionFixture()
        assertEquals(DeleteAccountResult.Cancelled, fixture.delete(FakeAuthAnswer.Deny))
        fixture.assertSessionKept()
    }

    @Test
    fun deletePageThatCantOpenOrFailsKeepsTheSession() = runTest {
        val sheets = mapOf(
            AuthSheet { throw AuthSheetException("No browser") } to AccountError.NoBrowser,
            AuthSheet { url -> "$redirectUri?error=server_error&state=${Url(url).parameters["state"]}" } to
                AccountError.DeleteAccountFailed,
            // The sign-in answer is not a deletion.
            AuthSheet { url -> "$redirectUri?code=abc&state=${Url(url).parameters["state"]}" } to
                AccountError.DeleteAccountFailed,
        )
        sheets.forEach { (sheet, error) ->
            val fixture = DeletionFixture()
            assertEquals(DeleteAccountResult.Failed(error), fixture.account.deleteAccount(sheet))
            fixture.assertSessionKept()
        }
    }

    // A session replaced or wiped while a request is under way

    /** Answers the workspace list only when the test says, and signs in as account B. */
    private class SlowService : MobiusAccountService {
        val workspacesReply = CompletableDeferred<Result<List<Workspace>>>()
        override fun authorizeUrl(codeChallenge: String, state: String, forceLogin: Boolean) =
            "https://auth.example/?state=$state"
        override fun deleteAccountUrl(state: String) = "https://delete.example/?state=$state"
        override suspend fun exchange(code: String, codeVerifier: String, device: DeviceInfo) =
            AccountSession("token-b", AccountProfile("acc_b", "b@example.com", "B"))
        override suspend fun workspaces(token: String) = workspacesReply.await().getOrThrow()
        override suspend fun webSession(token: String, returnTo: String) = FirstPage(returnTo)
        override suspend fun revoke(token: String) {}
    }

    private val approvingSheet = AuthSheet { url -> "$redirectUri?code=c&state=${Url(url).parameters["state"]}" }

    /** Account A, signed in, whose delete-account page was opened lately, with local data to wipe. */
    private inner class SessionFixture {
        val tokens = MemoryTokenStore("token-a")
        val store = signedInStore().apply {
            putString("account_email", "a@example.com")
            putString("account_delete_pending", "0")
            putString("recent_files", "content://doc/1\treport.pdf\tapplication/pdf")
            putString("sharedFolders.ids", "f1")
            putString("sharedFolder.f1", "content://tree/1")
        }
        val service = SlowService()
        var platformWipes = 0
        val wipeGate = CompletableDeferred<Unit>()
        val account = Account(
            service,
            tokens,
            store,
            localData = LocalAccountData {
                platformWipes++
                wipeGate.await()
            },
            now = { 0L },
        )
    }

    @Test
    fun replyForAnEarlierSessionLeavesTheNewOneAlone() = runTest {
        val replies = listOf(
            Result.success(listOf(Workspace("mob_a", "A's", "https://a.example"))),
            Result.failure(AccountException.Unauthorized()),
        )
        replies.forEach { reply ->
            val fixture = SessionFixture()
            fixture.wipeGate.complete(Unit)
            val load = async { fixture.account.loadWorkspaces() }
            runCurrent()
            fixture.account.signOut()
            assertEquals(SignInResult.Success, fixture.account.signIn(approvingSheet, device))

            fixture.service.workspacesReply.complete(reply)
            assertEquals(WorkspacesResult.SignedOut, load.await())
            assertEquals("token-b", fixture.tokens.token)
            assertEquals("b@example.com", assertIs<AccountState.SignedIn>(fixture.account.state.value).profile.email)
            assertEquals(emptyList(), fixture.account.workspaceUrls)
            assertEquals(0, fixture.platformWipes)
        }
    }

    @Test
    fun signInDuringAWipeWaitsForItAndStays() = runTest {
        val fixture = SessionFixture()
        fixture.service.workspacesReply.complete(Result.failure(AccountException.Unauthorized()))
        val load = async { fixture.account.loadWorkspaces() }
        runCurrent()
        assertEquals(1, fixture.platformWipes)

        val signIn = async { fixture.account.signIn(approvingSheet, device) }
        runCurrent()
        assertEquals("token-a", fixture.tokens.token)

        fixture.wipeGate.complete(Unit)
        assertEquals(SignInResult.Success, signIn.await())
        assertEquals(WorkspacesResult.SignedOut, load.await())
        assertEquals("token-b", fixture.tokens.token)
        assertEquals("b@example.com", assertIs<AccountState.SignedIn>(fixture.account.state.value).profile.email)
        assertNull(fixture.store.getString("recent_files"))
    }

    @Test
    fun signingOutDuringAWipeStillWipesEverything() = runTest {
        val fixture = SessionFixture()
        var pushTokenDeletions = 0
        registerForPush("push-token")
        PushBridge.tokenDeletionHandler = {
            pushTokenDeletions++
            PushBridge.tokenDeletionFinished(true)
        }
        try {
            fixture.service.workspacesReply.complete(Result.failure(AccountException.Unauthorized()))
            val load = async { fixture.account.loadWorkspaces() }
            runCurrent()
            assertEquals(1, fixture.platformWipes)

            // Signing out leaves the workspace screen, which cancels its request.
            load.cancel()
            val signOut = async { fixture.account.signOut() }
            runCurrent()
            fixture.wipeGate.complete(Unit)
            signOut.await()

            assertNull(fixture.tokens.token)
            assertEquals(AccountState.SignedOut(SignOutReason.AccountDeleted), fixture.account.state.value)
            assertNull(fixture.store.getString("recent_files"))
            assertNull(fixture.store.getString("sharedFolders.ids"))
            assertNull(fixture.store.getString("sharedFolder.f1"))
            assertNull(PushBridge.token.value)
            assertEquals(1, pushTokenDeletions)
        } finally {
            PushBridge.tokenDeletionHandler = null
        }
    }

    @Test
    fun wipeThatThePlatformNeverAnswersStillFinishes() = runTest {
        val fixture = SessionFixture()
        fixture.service.workspacesReply.complete(Result.failure(AccountException.Unauthorized()))

        // wipeGate is never completed: the platform's removal callback doesn't come.
        assertEquals(WorkspacesResult.SignedOut, fixture.account.loadWorkspaces())
        assertEquals(1, fixture.platformWipes)
        assertEquals(AccountState.SignedOut(SignOutReason.AccountDeleted), fixture.account.state.value)
        assertNull(fixture.store.getString("recent_files"))

        assertEquals(SignInResult.Success, fixture.account.signIn(approvingSheet, device))
        assertEquals("token-b", fixture.tokens.token)
    }

    // Notification URL allowlist

    @Test
    fun notificationsOpenOnlyAccountWorkspaces() {
        val account = listOf("https://acme.mobius.you")
        assertEquals("https://acme.mobius.you", notificationWorkspace("https://ACME.mobius.you/x", account))
        assertNull(notificationWorkspace("https://typed.example.com/chat/1", account))
        assertNull(notificationWorkspace("https://evil.example.com/", account))
        assertNull(notificationWorkspace("javascript:alert(1)", account))
        assertNull(notificationWorkspace("https://acme.mobius.you/x", emptyList()))
    }
}

/** RFC 7636: 43 to 128 characters from the unreserved set. */
private fun isValidVerifier(verifier: String): Boolean = Regex("""^[A-Za-z0-9\-._~]{43,128}$""").matches(verifier)
