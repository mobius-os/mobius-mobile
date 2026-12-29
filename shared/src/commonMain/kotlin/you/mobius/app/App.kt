package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch

internal val Accent = Color(0xFF6B53D4)

/** Height and shape of the sign-in button. */
internal val CONTROL_HEIGHT = 48.dp
internal val ControlShape = RoundedCornerShape(12.dp)

@Composable
@Preview
fun App() {
    MobiusTheme {
        val store = rememberKeyValueStore()

        val tokenStore = rememberTokenStore()
        val platformAuthSheet = rememberAuthSheet()
        val fakeAuthSheet = remember { FakeAuthSheet() }
        val localData = rememberLocalAccountData()
        val fake = LocalInspectionMode.current
        val authSheet = if (fake) fakeAuthSheet else platformAuthSheet
        val account = remember(fake) {
            PushBridge.restoreTokenDeletion(store)
            val service = if (fake) FakeMobiusAccountService({ FakeServerConfig() }) else HttpMobiusAccountService()
            Account(service, tokenStore, store, localData = localData)
        }
        // Signed out while offline: finish that at launch, or when the user comes back to the app.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { PushBridge.retryTokenDeletion() }
        val accountState by account.state.collectAsState()
        // The staging app opens only a Möbius on staging; the production app opens any without asking.
        val workspaceChecker =
            remember(fake) { if (fake) WorkspaceChecker(MobiusEnvironment.Production) else WorkspaceChecker() }
        // A workspace the check didn't let open, and why; shown over the workspaces.
        var refused by remember { mutableStateOf<Pair<String, WorkspaceRefusal>?>(null) }
        val scope = rememberCoroutineScope()
        var signingIn by remember { mutableStateOf(false) }
        var signInError by remember { mutableStateOf<AccountError?>(null) }
        // Set once the user put off the AI data sharing answer. Also at launch while a deletion may have
        // happened: the workspace list must ask the server first (see below).
        var consentPutOff by rememberSaveable { mutableStateOf(account.deletionPending) }
        // The AI data sharing screen, opened from the account menu or the workspace's settings.
        var consentOpened by rememberSaveable { mutableStateOf(false) }
        val signIn: (forceLogin: Boolean) -> Unit = { forceLogin ->
            signingIn = true
            consentPutOff = false
            signInError = null
            scope.launch {
                val result = account.signIn(authSheet, deviceInfo(), forceLogin)
                signInError = (result as? SignInResult.Failed)?.error
                signingIn = false
            }
        }

        // Set while the delete-account screen is open; it stays open to say the account was deleted.
        var deleteStep by remember { mutableStateOf<DeleteAccountStep?>(null) }
        val deleteAccount: () -> Unit = {
            deleteStep = DeleteAccountStep.Deleting
            scope.launch {
                deleteStep = when (val result = account.deleteAccount(authSheet)) {
                    DeleteAccountResult.Deleted -> DeleteAccountStep.Deleted
                    DeleteAccountResult.Cancelled -> DeleteAccountStep.Intro()
                    is DeleteAccountResult.Failed -> DeleteAccountStep.Intro(result.error)
                }
            }
        }

        // Starts on the workspace opened last, so the user doesn't have to pick it every time.
        // Not while a deletion may have happened: the workspace list first asks the server, which wipes if so.
        var openedUrl by rememberSaveable {
            mutableStateOf(
                account.lastWorkspace.takeUnless { account.deletionPending || SharedApp.link.value != null },
            )
        }
        // A page inside the opened workspace to start on instead of its own address.
        var startUrl by rememberSaveable { mutableStateOf<String?>(null) }
        // Counts up to open the same page again, when the user left it and opens its shared link once more.
        var sharedOpenings by rememberSaveable { mutableIntStateOf(0) }

        // Location is tracked for the open workspace only (in the background too); leaving it stops that.
        val openWorkspace = { workspace: String?, start: String? ->
            if (workspace == null || originOf(workspace) != LocationBridge.trackedOrigin()) LocationBridge.stop()
            if (workspace != null) account.lastWorkspace = workspace
            openedUrl = workspace
            startUrl = start
        }

        val notificationUrl by PushBridge.notificationUrl.collectAsState()
        val deleting = deleteStep != null
        LaunchedEffect(notificationUrl, deleting) {
            val target = notificationUrl ?: return@LaunchedEffect
            // Not over the delete-account screen; after it, a deleted account has no workspace to open.
            if (deleting) return@LaunchedEffect
            PushBridge.notificationHandled()
            // Only open pages of the user's own workspaces, never arbitrary sites.
            notificationWorkspace(target, account.workspaceUrls)
                ?.let { workspace -> openWorkspace(workspace, target) }
        }

        // An app someone shared opens on its App Store page in the user's workspace: straight away if they
        // have one running, else in the one they pick from the list. Signed out, it waits for the sign-in.
        val sharedApp by SharedApp.link.collectAsState()
        // Whether it waits for the user: the app looked, and couldn't open it by itself.
        var sharedAppAsks by remember { mutableStateOf(false) }
        val openSharedApp = { workspace: String, link: SharedAppLink ->
            SharedApp.done()
            sharedOpenings++
            openWorkspace(workspace, storePage(workspace, link.listing))
        }
        val signedIn = accountState as? AccountState.SignedIn
        LaunchedEffect(sharedApp, signedIn != null, deleting) {
            sharedAppAsks = false
            val link = sharedApp ?: return@LaunchedEffect
            if (signedIn == null || deleting) return@LaunchedEffect
            val only = (account.loadWorkspaces() as? WorkspacesResult.Loaded)?.workspaces
                ?.filter { it.canOpenSharedApp }?.singleOrNull()
            if (only != null) {
                openSharedApp(only.url, link)
            } else {
                sharedAppAsks = true
                openWorkspace(null, null)
            }
        }

        val currentDeleteStep = deleteStep
        val url = openedUrl
        when {
            url == null && currentDeleteStep != null -> DeleteAccountScreen(
                step = currentDeleteStep,
                onContinue = deleteAccount,
                onCancel = { deleteStep = null },
                // Signed out by now, so this shows the start screen.
                onDone = { deleteStep = null },
            )

            // Before any workspace, however it was opened: the one opened last, a tap or a notification.
            signedIn != null &&
                (consentOpened || signedIn.asksAiConsent(opening = url != null, putOff = consentPutOff)) ->
                AiConsentScreen(
                    agreed = !signedIn.needsAiConsent,
                    onAgree = {
                        account.agreeToAiSharing()
                        consentOpened = false
                    },
                    onRefuse = {
                        account.withdrawAiConsent()
                        consentPutOff = true
                        consentOpened = false
                        openWorkspace(null, null)
                    },
                    onDone = { consentOpened = false },
                )

            url == null -> when (val state = accountState) {
                // Signed in, the workspaces are the first screen; Back from there leaves the app.
                is AccountState.SignedIn -> WorkspacesScreen(
                    profile = state.profile,
                    loadWorkspaces = account::loadWorkspaces,
                    sharedApp = sharedApp?.takeIf { sharedAppAsks },
                    onOpen = { workspace ->
                        val link = sharedApp
                        if (link != null && workspace.canOpenSharedApp) {
                            openSharedApp(workspace.url, link)
                        } else {
                            SharedApp.done()
                            openWorkspace(workspace.url, null)
                        }
                    },
                    onSharedAppDone = SharedApp::done,
                    onSignOut = {
                        SharedApp.done()
                        scope.launch { account.signOut() }
                    },
                    onDeleteAccount = { deleteStep = DeleteAccountStep.Intro() },
                    onAiSharing = { consentOpened = true }.takeIf { account.asksAiConsent },
                )

                is AccountState.SignedOut -> StartScreen {
                    SignInSection(
                        signingIn = signingIn,
                        signedOutReason = state.reason,
                        forSharedApp = sharedApp != null,
                        error = signInError,
                        onSignIn = { signIn(false) },
                        onUseDifferentAccount = { signIn(true) },
                    )
                }
            }

            else -> key(url, startUrl, sharedOpenings) {
                val page = startUrl ?: url
                // Whether the web view may open the workspace at all, see WorkspaceChecker.
                var checked by remember { mutableStateOf(!workspaceChecker.needed) }
                // Null while the web view is being signed in to mobius.you, so the workspace doesn't ask again.
                var firstPage by remember {
                    mutableStateOf(if (account.needsWebSession(url)) null else FirstPage(page))
                }
                LaunchedEffect(Unit) {
                    if (!checked) {
                        val refusal = workspaceChecker.check(url)
                        if (refusal != null) {
                            refused = url to refusal
                            openWorkspace(null, null)
                            return@LaunchedEffect
                        }
                        checked = true
                    }
                    if (firstPage != null) return@LaunchedEffect
                    val first = account.webSessionPage(url, page)
                    // Null when the token was rejected: back to the start screen, which says why.
                    if (first != null) firstPage = first else openWorkspace(null, null)
                }
                when (val first = firstPage.takeIf { checked }) {
                    null -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Accent)
                    }

                    else -> WebContainer(
                        url = page,
                        firstPage = first,
                        // Only now that the hand-off took the web view to the workspace is it signed in.
                        onWorkspaceLoaded = { if (first.url != page) account.webSessionDone(url) },
                        // Signed out in the page: sign out of the app too, which shows the start screen.
                        onSignOut = {
                            openWorkspace(null, null)
                            scope.launch { account.signOut() }
                        },
                        onAiSharing = { consentOpened = true },
                        onLeave = { openWorkspace(null, null) },
                    )
                }
            }
        }

        refused?.let { (workspace, refusal) ->
            WorkspaceRefusedDialog(
                workspace = workspace,
                refusal = refusal,
                onDismiss = { refused = null },
                onTryAgain = {
                    refused = null
                    openWorkspace(workspace, null)
                },
            )
        }

        FakeAuthDialog(fakeAuthSheet)
    }
}

/** The app's colors; also used by the store screenshots, so they match the app. */
@Composable
internal fun MobiusTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = Color.Black,
            surface = Color.Black,
        ),
        content = content,
    )
}

@Composable
internal fun StartScreen(signIn: @Composable () -> Unit) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.screenInsets),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StartIntro()
            Spacer(Modifier.height(32.dp))
            signIn()
        }
    }
}
