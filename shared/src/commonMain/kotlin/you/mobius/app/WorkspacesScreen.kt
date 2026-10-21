package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import you.mobius.app.Lavender

private const val MOBIUS_WEBSITE = "https://mobius.you"
private val DimText = Color.White.copy(alpha = 0.6f)

/** The signed-in account's workspaces, loaded again each time the screen opens. */
@Composable
internal fun WorkspacesScreen(
    profile: AccountProfile,
    loadWorkspaces: suspend () -> WorkspacesResult,
    onOpen: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    var result by remember { mutableStateOf<WorkspacesResult?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        result = null
        result = loadWorkspaces()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeContentPadding()
            .padding(horizontal = 24.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(0.dp, 16.dp, 0.dp, 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Your Möbius",
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )

                AccountMenu(profile, onSignOut)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(0.dp, 0.dp, 0.dp, 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Open existing workspaces",
                    color = Color.Gray,
                    fontSize = 14.sp,
                )
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            when (val current = result) {
                null, WorkspacesResult.SignedOut -> item { Centered { CircularProgressIndicator(color = Accent) } }

                is WorkspacesResult.Failed -> item {
                    Centered {
                        Text(current.message, color = Color.White, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton("Try again") { attempt++ }
                    }
                }

                is WorkspacesResult.Loaded -> if (current.workspaces.isEmpty()) {
                    item {
                        val uriHandler = LocalUriHandler.current
                        Centered {
                            Text("No workspaces yet", color = Color.White, fontSize = 18.sp)
                            Spacer(Modifier.height(16.dp))
                            PrimaryButton("Open mobius.you") { uriHandler.openUri(MOBIUS_WEBSITE) }
                        }
                    }
                } else {
                    items(current.workspaces, key = { it.id }) { workspace ->
                        WorkspaceRow(workspace, onOpen = { onOpen(workspace.url) })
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
private fun WorkspaceRow(workspace: Workspace, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, Accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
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
        "failed" -> Color(0xFFFF6B6B)
        else -> DimText
    }
    Text(
        text = status.replaceFirstChar { it.uppercase() },
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .border(1.dp, color, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun AccountMenu(profile: AccountProfile, onSignOut: () -> Unit) {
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
            DropdownMenuItem(
                text = { Text("Sign out") },
                onClick = {
                    expanded = false
                    onSignOut()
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
            text = "Möbius · A self-hosted AI workspace",
            color = DimText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = buildAnnotatedString {
                append("Your apps and AI agents. ")
                withStyle(SpanStyle(color = Lavender)) { append("One workspace.") }
            },
            color = Color.White,
            fontSize = 40.sp,
            lineHeight = 44.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-1).sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Möbius brings chat, AI agents, and the apps they build into one workspace. Ask for a habit " +
                "tracker, a news brief, or a tool for your project. Use the result beside the conversation, keep " +
                "its source, and open the same workspace on your phone.",
            color = DimText,
            fontSize = 16.sp,
            lineHeight = 24.sp,
        )
    }
}

/**
 * The start screen's sign-in part: the button, a link to sign in with another account than the one the
 * browser is signed in to, and below them why the user was signed out or sign-in failed.
 */
@Composable
internal fun SignInSection(
    signingIn: Boolean,
    message: String?,
    error: String?,
    onSignIn: () -> Unit,
    onUseDifferentAccount: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        StartButton("Sign in with Möbius", loading = signingIn, onClick = onSignIn)
        TextButton(onClick = onUseDifferentAccount, enabled = !signingIn) {
            Text("Use a different account", color = DimText)
        }
        when {
            error != null -> {
                Text(
                    text = error,
                    color = Color(0xFFFF6B6B),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
                TextButton(onClick = onSignIn, enabled = !signingIn) { Text("Try again", color = Accent) }
            }

            message != null -> Text(
                text = message,
                color = DimText,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** The start screen's white action button; [loading] disables it and shows a spinner in place of [text]. */
@Composable
internal fun StartButton(text: String, loading: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
        shape = ControlShape,
        colors = buttonColors(
            containerColor = Lavender,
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
