package you.mobius.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

internal val Accent = Color(0xFF6B53D4)
private val ErrorColor = Color(0xFFFF6B6B)

/** Height and shape of the start screen's buttons, address field and recent workspace rows. */
internal val CONTROL_HEIGHT = 48.dp
internal val ControlShape = RoundedCornerShape(12.dp)

@Composable
@Preview
fun App() {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = Color.Black,
            surface = Color.Black,
        ),
    ) {
        val store = rememberKeyValueStore()
        var recentWorkspaces by remember { mutableStateOf(store.loadRecentWorkspaces()) }
        val updateRecentWorkspaces = { urls: List<String> ->
            recentWorkspaces = urls
            store.saveRecentWorkspaces(urls)
        }

        val debug = isDebugBuild()
        var serverSettings by remember { mutableStateOf(if (debug) store.loadServerSettings() else ServerSettings()) }
        var showDeveloperSettings by remember { mutableStateOf(false) }
        val currentServerSettings by rememberUpdatedState(serverSettings)
        val tokenStore = rememberTokenStore()
        val platformAuthSheet = rememberAuthSheet()
        val fakeAuthSheet = remember { FakeAuthSheet() }
        val fake = serverSettings.kind == ServerKind.Fake
        val account = remember(fake, serverSettings.baseUrl()) {
            val service = if (fake) {
                FakeMobiusAccountService({ currentServerSettings.fake })
            } else {
                HttpMobiusAccountService(serverSettings.baseUrl())
            }
            Account(service, tokenStore, store)
        }
        val accountState by account.state.collectAsState()
        val scope = rememberCoroutineScope()
        var signingIn by remember { mutableStateOf(false) }
        var signInError by remember { mutableStateOf<String?>(null) }
        val signIn: () -> Unit = {
            signingIn = true
            signInError = null
            scope.launch {
                val result = account.signIn(if (fake) fakeAuthSheet else platformAuthSheet, deviceInfo())
                signInError = (result as? SignInResult.Failed)?.message
                signingIn = false
            }
        }

        // With a single workspace, launch straight into it; leaving it still shows the start screen.
        // Signed in, the app starts on Your workspaces instead.
        var openedUrl by rememberSaveable {
            mutableStateOf(recentWorkspaces.singleOrNull()?.takeIf { accountState is AccountState.SignedOut })
        }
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
            notificationWorkspace(target, recentWorkspaces, account.workspaceUrls)
                ?.let { workspace -> openWorkspace(workspace, target) }
        }

        val onDeveloperSettings = if (debug) ({ showDeveloperSettings = true }) else null
        when (val url = openedUrl) {
            null -> when (val state = accountState) {
                is AccountState.SignedIn -> WorkspacesScreen(
                    profile = state.profile,
                    loadWorkspaces = account::loadWorkspaces,
                    onOpen = { openWorkspace(it, null) },
                    onSignOut = { scope.launch { account.signOut() } },
                    onDeveloperSettings = onDeveloperSettings,
                )

                is AccountState.SignedOut -> StartScreen(
                    recentWorkspaces = recentWorkspaces,
                    onOpen = { openWorkspace(it, null) },
                    onRemove = { updateRecentWorkspaces(recentWorkspaces - it) },
                    signIn = {
                        SignInSection(
                            signingIn = signingIn,
                            message = state.message,
                            error = signInError,
                            onSignIn = signIn,
                        )
                    },
                    footer = {
                        if (onDeveloperSettings != null) {
                            TextButton(onClick = onDeveloperSettings) {
                                Text(
                                    "Developer settings · ${serverSettings.label}",
                                    color = Color.White.copy(alpha = 0.4f),
                                )
                            }
                        }
                    },
                )
            }

            else -> key(url, startUrl) {
                WebContainer(
                    startUrl ?: url,
                    onLoaded = { updateRecentWorkspaces(addRecentWorkspace(recentWorkspaces, url)) },
                    onClose = { openWorkspace(null, null) },
                )
            }
        }

        FakeAuthDialog(fakeAuthSheet)
        if (showDeveloperSettings) {
            DeveloperSettingsDialog(
                settings = serverSettings,
                onSave = {
                    serverSettings = it
                    store.saveServerSettings(it)
                    showDeveloperSettings = false
                },
                onDismiss = { showDeveloperSettings = false },
            )
        }
    }
}

@Composable
private fun StartScreen(
    recentWorkspaces: List<String>,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    signIn: @Composable () -> Unit,
    footer: @Composable () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    val isValid = isValidUrl(url)
    val showError = url.isNotBlank() && !isValid
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Dismiss the keyboard first so the web view doesn't open squeezed and then resize.
    val open = { target: String ->
        focusManager.clearFocus()
        keyboard?.hide()
        onOpen(target)
    }
    val submit = { if (isValid) open(normalizeUrl(url)) }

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
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StartIntro()
            Spacer(Modifier.height(32.dp))
            signIn()
            val interactionSource = remember { MutableInteractionSource() }
            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                errorTextColor = Color.White,
                cursorColor = Accent,
                errorCursorColor = ErrorColor,
                focusedBorderColor = Accent,
                unfocusedBorderColor = Accent.copy(alpha = 0.5f),
                errorBorderColor = ErrorColor,
                focusedLabelColor = Accent,
                unfocusedLabelColor = Color.White.copy(alpha = 0.6f),
                errorLabelColor = ErrorColor,
                errorSupportingTextColor = ErrorColor,
                focusedPlaceholderColor = Color.White.copy(alpha = 0.4f),
                unfocusedPlaceholderColor = Color.White.copy(alpha = 0.4f),
            )
            // BasicTextField with the outlined decoration, for a field less tall than OutlinedTextField's 56dp.
            BasicTextField(
                value = url,
                onValueChange = { url = it },
                modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                cursorBrush = SolidColor(if (showError) ErrorColor else Accent),
                singleLine = true,
                interactionSource = interactionSource,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            ) { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = url,
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = true,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = interactionSource,
                    isError = showError,
                    label = { Text("Workspace address") },
                    placeholder = { Text("yourcompany.example.com", fontSize = 15.sp) },
                    colors = fieldColors,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    container = {
                        OutlinedTextFieldDefaults.Container(
                            enabled = true,
                            isError = showError,
                            interactionSource = interactionSource,
                            colors = fieldColors,
                            shape = ControlShape,
                        )
                    },
                )
            }
            if (showError) {
                Text(
                    text = "Check the address, e.g. yourcompany.example.com",
                    color = ErrorColor,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = submit,
                enabled = isValid,
                modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
                shape = ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent,
                    contentColor = Color.White,
                    disabledContainerColor = Accent.copy(alpha = 0.4f),
                    disabledContentColor = Color.White.copy(alpha = 0.6f),
                ),
            ) {
                Icon(OpenInNewIcon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Connect to workspace", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            if (recentWorkspaces.isNotEmpty()) {
                var recentExpanded by rememberSaveable { mutableStateOf(false) }
                val arrowRotation by animateFloatAsState(if (recentExpanded) 180f else 0f)
                Spacer(Modifier.height(24.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { recentExpanded = !recentExpanded }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Recent workspaces (${recentWorkspaces.size})",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        ExpandIcon,
                        contentDescription = if (recentExpanded) "Hide recent workspaces" else "Show recent workspaces",
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp).rotate(arrowRotation),
                    )
                }
                AnimatedVisibility(
                    visible = recentExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column {
                        recentWorkspaces.forEach { workspace ->
                            RecentWorkspaceRow(
                                url = workspace,
                                onOpen = { open(workspace) },
                                onRemove = { onRemove(workspace) },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            footer()
        }
    }
}

@Composable
private fun RecentWorkspaceRow(url: String, onOpen: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(ControlShape)
            .border(1.dp, Accent.copy(alpha = 0.5f), ControlShape)
            .clickable(onClick = onOpen)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = displayUrl(url),
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove, modifier = Modifier.size(40.dp)) {
            Icon(
                CloseIcon,
                contentDescription = "Remove ${displayUrl(url)}",
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private val ExpandIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ExpandMore",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(16.59f, 8.59f)
            lineTo(12f, 13.17f)
            lineTo(7.41f, 8.59f)
            lineTo(6f, 10f)
            lineToRelative(6f, 6f)
            lineToRelative(6f, -6f)
            close()
        }
    }.build()
}

private val OpenInNewIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "OpenInNew",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(19f, 19f)
            horizontalLineTo(5f)
            verticalLineTo(5f)
            horizontalLineToRelative(7f)
            verticalLineTo(3f)
            horizontalLineTo(5f)
            curveToRelative(-1.11f, 0f, -2f, 0.9f, -2f, 2f)
            verticalLineToRelative(14f)
            curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f)
            horizontalLineToRelative(14f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f)
            verticalLineToRelative(-7f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(7f)
            close()
            moveTo(14f, 3f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(3.59f)
            lineToRelative(-9.83f, 9.83f)
            lineToRelative(1.41f, 1.41f)
            lineTo(19f, 6.41f)
            verticalLineTo(10f)
            horizontalLineToRelative(2f)
            verticalLineTo(3f)
            horizontalLineToRelative(-7f)
            close()
        }
    }.build()
}
