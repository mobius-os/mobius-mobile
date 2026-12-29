package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonDefaults.buttonColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.ai_data_sharing
import you.mobius.app.resources.delete_account
import you.mobius.app.resources.error_delete_account_failed
import you.mobius.app.resources.error_network
import you.mobius.app.resources.error_no_browser
import you.mobius.app.resources.error_other_account_deleted
import you.mobius.app.resources.error_sign_in_denied
import you.mobius.app.resources.error_sign_in_failed
import you.mobius.app.resources.error_workspaces_failed
import you.mobius.app.resources.not_now
import you.mobius.app.resources.open_website
import you.mobius.app.resources.privacy_policy
import you.mobius.app.resources.shared_app_needs_own
import you.mobius.app.resources.shared_app_not_running
import you.mobius.app.resources.shared_app_set_up
import you.mobius.app.resources.sign_in
import you.mobius.app.resources.sign_in_for_shared_app
import you.mobius.app.resources.sign_out
import you.mobius.app.resources.signed_out_account_deleted
import you.mobius.app.resources.signed_out_session_expired
import you.mobius.app.resources.start_description
import you.mobius.app.resources.start_headline
import you.mobius.app.resources.start_headline_highlight
import you.mobius.app.resources.start_tagline
import you.mobius.app.resources.status_failed
import you.mobius.app.resources.status_other_environment
import you.mobius.app.resources.status_starting
import you.mobius.app.resources.status_stopped
import you.mobius.app.resources.try_again
import you.mobius.app.resources.use_different_account
import you.mobius.app.resources.workspaces_empty
import you.mobius.app.resources.workspaces_shared_app
import you.mobius.app.resources.workspaces_subtitle
import you.mobius.app.resources.workspaces_title

internal val DimText = Color.White.copy(alpha = 0.6f)

/** Errors, failures, and actions that can't be undone. */
internal val Danger = Color(0xFFFF6B6B)

/**
 * The signed-in account's workspaces, loaded again each time the screen opens. With [sharedApp], the
 * user picks where to open it, or sets up a Möbius for it in the browser if none is their own.
 * [onSharedAppDone]: the browser has it, or the user went on without it. The account menu has AI data
 * sharing only with [onAiSharing].
 */
@Composable
internal fun WorkspacesScreen(
    profile: AccountProfile,
    loadWorkspaces: suspend () -> WorkspacesResult,
    onOpen: (Workspace) -> Unit,
    onSignOut: () -> Unit,
    onDeleteAccount: () -> Unit,
    sharedApp: SharedAppLink? = null,
    onSharedAppDone: () -> Unit = {},
    onAiSharing: (() -> Unit)? = null,
) {
    var result by remember { mutableStateOf<WorkspacesResult?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt, sharedApp) {
        if (result !is WorkspacesResult.Loaded) result = null
        result = loadWorkspaces()
    }
    val workspaces = (result as? WorkspacesResult.Loaded)?.workspaces
    // The user picks where a shared app opens, if anywhere can open it. If not, a message above the list says why.
    val choosing = sharedApp != null && workspaces?.any { it.canOpenSharedApp } == true
    val cannotOpen = sharedApp != null && workspaces != null && !choosing
    val listState = rememberLazyListState()
    // A list already on screen would stay at its first workspace, with the message out of view above it.
    LaunchedEffect(cannotOpen) { if (cannotOpen) listState.scrollToItem(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.screenInsets)
            .padding(horizontal = 24.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(0.dp, 16.dp, 0.dp, 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.workspaces_title),
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )

                AccountMenu(profile, onSignOut, onDeleteAccount, onAiSharing)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(0.dp, 0.dp, 0.dp, 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        if (choosing) Res.string.workspaces_shared_app else Res.string.workspaces_subtitle,
                    ),
                    color = Color.Gray,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                if (choosing) {
                    TextButton(onClick = onSharedAppDone) {
                        Text(stringResource(Res.string.not_now), color = Color.White)
                    }
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            when (val current = result) {
                null, WorkspacesResult.SignedOut -> item { Centered { CircularProgressIndicator(color = Accent) } }

                is WorkspacesResult.Failed -> item {
                    Centered {
                        Text(current.error.text(), color = Color.White, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton(stringResource(Res.string.try_again)) { attempt++ }
                    }
                }

                is WorkspacesResult.Loaded -> {
                    if (sharedApp != null && !choosing) {
                        val hasOwn = current.workspaces.any { it.isOwn }
                        item {
                            val uriHandler = LocalUriHandler.current
                            Centered {
                                Text(
                                    stringResource(
                                        if (hasOwn) {
                                            Res.string.shared_app_not_running
                                        } else {
                                            Res.string.shared_app_needs_own
                                        },
                                    ),
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(16.dp))
                                if (hasOwn) {
                                    PrimaryButton(stringResource(Res.string.try_again)) {
                                        result = null
                                        attempt++
                                    }
                                } else {
                                    PrimaryButton(stringResource(Res.string.shared_app_set_up)) {
                                        uriHandler.openUri(sharedAppSetupPage(sharedApp.listing))
                                        onSharedAppDone()
                                    }
                                }
                            }
                        }
                    } else if (current.workspaces.isEmpty()) {
                        item {
                            val uriHandler = LocalUriHandler.current
                            Centered {
                                Text(stringResource(Res.string.workspaces_empty), color = Color.White, fontSize = 18.sp)
                                Spacer(Modifier.height(16.dp))
                                PrimaryButton(stringResource(Res.string.open_website)) {
                                    uriHandler.openUri(MobiusEnvironment.current.website)
                                }
                            }
                        }
                    }
                    items(current.workspaces, key = { it.id }) { workspace ->
                        WorkspaceRow(
                            workspace,
                            enabled = !choosing || workspace.canOpenSharedApp,
                            onOpen = { onOpen(workspace) },
                        )
                    }
                }
            }
        }
    }
}

@Preview
@Composable
private fun WorkspacesScreenPreview() {
    WorkspacesScreen(
        profile = AccountProfile(email = "test@example.com", name = "Test User"),
        loadWorkspaces = {
            WorkspacesResult.Loaded(
                listOf(
                    Workspace("mob_1", "Acme", "https://example.com"),
                    Workspace("mob_2", "Side project", "https://example.org", "starting"),
                    Workspace("mob_3", "Archive", "https://example.net", "stopped"),
                ),
            )
        },
        onOpen = {},
        onSignOut = {},
        onDeleteAccount = {},
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = buttonColors(containerColor = Accent, contentColor = Color.White),
    ) {
        Text(text, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun WorkspaceRow(workspace: Workspace, enabled: Boolean, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, Accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = workspace.name,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = displayUrl(workspace.url),
                color = DimText,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (workspace.status != STATUS_RUNNING) {
            Spacer(Modifier.width(8.dp))
            StatusBadge(workspace.status)
        }
    }
}

@Composable
private fun StatusBadge(status: String) {
    val color = when (status) {
        "starting" -> Color(0xFFFFC857)
        "failed" -> Danger
        else -> DimText
    }
    Text(
        text = when (status) {
            "starting" -> stringResource(Res.string.status_starting)

            "stopped" -> stringResource(Res.string.status_stopped)

            "failed" -> stringResource(Res.string.status_failed)

            // Its Möbius is switched to the other mobius.you (production, for the staging app).
            "other_environment" -> stringResource(Res.string.status_other_environment)

            // A status this version doesn't know yet, in the server's words.
            else -> status.replace('_', ' ').replaceFirstChar { it.uppercase() }
        },
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .border(1.dp, color, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun AccountMenu(
    profile: AccountProfile,
    onSignOut: () -> Unit,
    onDeleteAccount: () -> Unit,
    onAiSharing: (() -> Unit)?,
) {
    val uriHandler = LocalUriHandler.current
    var expanded by remember { mutableStateOf(false) }
    val initial = (profile.name.ifBlank { profile.email }).firstOrNull()?.uppercase() ?: "?"
    Box {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Accent)
                .clickable { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(initial, color = Color.White, fontWeight = FontWeight.Bold)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (profile.name.isNotBlank()) Text(profile.name, fontWeight = FontWeight.Bold)
                if (profile.email.isNotBlank()) Text(profile.email, color = DimText, fontSize = 14.sp)
            }
            HorizontalDivider()
            if (onAiSharing != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.ai_data_sharing)) },
                    onClick = {
                        expanded = false
                        onAiSharing()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.privacy_policy)) },
                onClick = {
                    expanded = false
                    uriHandler.openUri(MobiusEnvironment.current.privacyPolicy)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.sign_out)) },
                onClick = {
                    expanded = false
                    onSignOut()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.delete_account), color = Danger) },
                onClick = {
                    expanded = false
                    onDeleteAccount()
                },
            )
        }
    }
}

internal val Lavender = Color(0xFFB7A6FF)

/** What Möbius is, at the top of the start screen. */
@Composable
internal fun StartIntro() {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(Res.string.start_tagline),
            color = DimText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = buildAnnotatedString {
                append(stringResource(Res.string.start_headline))
                append(" ")
                withStyle(SpanStyle(color = Lavender)) { append(stringResource(Res.string.start_headline_highlight)) }
            },
            color = Color.White,
            fontSize = 40.sp,
            lineHeight = 44.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-1).sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(Res.string.start_description),
            color = DimText,
            fontSize = 16.sp,
            lineHeight = 24.sp,
        )
    }
}

/**
 * The start screen's sign-in part: the button, a link to sign in with another account than the one the
 * browser is signed in to, and below them why the user was signed out or sign-in failed. With
 * [forSharedApp] it says that an app someone shared waits for the sign-in.
 */
@Composable
internal fun SignInSection(
    signingIn: Boolean,
    signedOutReason: SignOutReason?,
    error: AccountError?,
    onSignIn: () -> Unit,
    onUseDifferentAccount: () -> Unit,
    forSharedApp: Boolean = false,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (forSharedApp) {
            Text(
                text = stringResource(Res.string.sign_in_for_shared_app),
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        StartButton(stringResource(Res.string.sign_in), loading = signingIn, onClick = onSignIn)
        TextButton(onClick = onUseDifferentAccount, enabled = !signingIn) {
            Text(stringResource(Res.string.use_different_account), color = DimText)
        }
        when {
            error != null -> {
                Text(
                    text = error.text(),
                    color = Danger,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
                TextButton(onClick = onSignIn, enabled = !signingIn) {
                    Text(stringResource(Res.string.try_again), color = Accent)
                }
            }

            signedOutReason != null -> Text(
                text = signedOutReason.text(),
                color = DimText,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
internal fun AccountError.text(): String = when (this) {
    AccountError.Network -> stringResource(Res.string.error_network)
    AccountError.SignInFailed -> stringResource(Res.string.error_sign_in_failed)
    AccountError.SignInDenied -> stringResource(Res.string.error_sign_in_denied)
    AccountError.NoBrowser -> stringResource(Res.string.error_no_browser)
    AccountError.WorkspacesFailed -> stringResource(Res.string.error_workspaces_failed)
    AccountError.DeleteAccountFailed -> stringResource(Res.string.error_delete_account_failed)
    AccountError.OtherAccountDeleted -> stringResource(Res.string.error_other_account_deleted)
    is AccountError.Server -> message
}

@Composable
private fun SignOutReason.text(): String = when (this) {
    SignOutReason.SessionExpired -> stringResource(Res.string.signed_out_session_expired)
    SignOutReason.AccountDeleted -> stringResource(Res.string.signed_out_account_deleted)
}

/** The start screen's action button, in [color]; [loading] disables it and shows a spinner in place of [text]. */
@Composable
internal fun StartButton(text: String, loading: Boolean = false, color: Color = Lavender, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
        shape = ControlShape,
        colors = buttonColors(
            containerColor = color,
            contentColor = Color.Black,
            disabledContainerColor = Color.White.copy(alpha = 0.4f),
            disabledContentColor = Color.Black.copy(alpha = 0.6f),
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        } else {
            Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}
