package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
        val fake = LocalInspectionMode.current
        val account = remember(fake) {
            val service = if (fake) FakeMobiusAccountService({ FakeServerConfig() }) else HttpMobiusAccountService()
            Account(service, tokenStore, store)
        }
        val accountState by account.state.collectAsState()
        val scope = rememberCoroutineScope()
        var signingIn by remember { mutableStateOf(false) }
        var signInError by remember { mutableStateOf<String?>(null) }
        // Signed in, the app starts on the workspaces; Back from there shows the start screen.
        var showWorkspaces by rememberSaveable { mutableStateOf(true) }
        val signIn: (forceLogin: Boolean) -> Unit = { forceLogin ->
            showWorkspaces = true
            signingIn = true
            signInError = null
            scope.launch {
                val result = account.signIn(if (fake) fakeAuthSheet else platformAuthSheet, deviceInfo(), forceLogin)
                signInError = (result as? SignInResult.Failed)?.message
                signingIn = false
            }
        }

        var openedUrl by rememberSaveable { mutableStateOf<String?>(null) }
        // A page inside the opened workspace to start on instead of its own address.
        var startUrl by rememberSaveable { mutableStateOf<String?>(null) }

        // Location is tracked for the open workspace only (in the background too); leaving it stops that.
        val openWorkspace = { workspace: String?, start: String? ->
            if (workspace == null || originOf(workspace) != LocationBridge.trackedOrigin()) LocationBridge.stop()
            openedUrl = workspace
            startUrl = start
        }

        val notificationUrl by PushBridge.notificationUrl.collectAsState()
        LaunchedEffect(notificationUrl) {
            val target = notificationUrl ?: return@LaunchedEffect
            PushBridge.notificationHandled()
            // Only open pages of the user's own workspaces, never arbitrary sites.
            notificationWorkspace(target, account.workspaceUrls)
                ?.let { workspace -> openWorkspace(workspace, target) }
        }

        when (val url = openedUrl) {
            null -> when (val state = accountState) {
                is AccountState.SignedIn -> if (showWorkspaces) {
                    SystemBackHandler { showWorkspaces = false }
                    WorkspacesScreen(
                        profile = state.profile,
                        loadWorkspaces = account::loadWorkspaces,
                        onOpen = { openWorkspace(it, null) },
                        onSignOut = { scope.launch { account.signOut() } },
                    )
                } else {
                    StartScreen { StartButton("Open your workspaces") { showWorkspaces = true } }
                }

                is AccountState.SignedOut -> StartScreen {
                    SignInSection(
                        signingIn = signingIn,
                        message = state.message,
                        error = signInError,
                        onSignIn = { signIn(false) },
                        onUseDifferentAccount = { signIn(true) },
                    )
                }
            }

            else -> key(url, startUrl) {
                WebContainer(
                    startUrl ?: url,
                    onClose = { openWorkspace(null, null) },
                )
            }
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
            .safeContentPadding(),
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
