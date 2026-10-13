package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Accent = Color(0xFF6B53D4)
private val ErrorColor = Color(0xFFFF6B6B)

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

        // With a single workspace, launch straight into it; leaving it still shows the start screen.
        var openedUrl by rememberSaveable { mutableStateOf(recentWorkspaces.singleOrNull()) }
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
            // Only open pages of workspaces the user has already been to, never arbitrary sites.
            recentWorkspaces.firstOrNull {
                isSameSite(it, target)
            }?.let { workspace -> openWorkspace(workspace, target) }
        }

        when (val url = openedUrl) {
            null -> StartScreen(
                recentWorkspaces = recentWorkspaces,
                onOpen = { openWorkspace(it, null) },
                onRemove = { updateRecentWorkspaces(recentWorkspaces - it) },
            )

            else -> key(url, startUrl) {
                WebContainer(
                    startUrl ?: url,
                    onLoaded = { updateRecentWorkspaces(addRecentWorkspace(recentWorkspaces, url)) },
                    onClose = { openWorkspace(null, null) },
                )
            }
        }
    }
}

@Composable
private fun StartScreen(recentWorkspaces: List<String>, onOpen: (String) -> Unit, onRemove: (String) -> Unit) {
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
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Workspace address") },
                placeholder = { Text("yourcompany.example.com") },
                supportingText = { if (showError) Text("Check the address, e.g. yourcompany.example.com") },
                isError = showError,
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                colors = OutlinedTextFieldDefaults.colors(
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
                ),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = submit,
                enabled = isValid,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent,
                    contentColor = Color.White,
                    disabledContainerColor = Accent.copy(alpha = 0.4f),
                    disabledContentColor = Color.White.copy(alpha = 0.6f),
                ),
            ) {
                Icon(OpenInNewIcon, contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(8.dp))
                Text("Connect to workspace", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            if (recentWorkspaces.isNotEmpty()) {
                Spacer(Modifier.height(32.dp))
                Text(
                    text = "Recent workspaces",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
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
}

@Composable
private fun RecentWorkspaceRow(url: String, onOpen: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, Accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = displayUrl(url),
            color = Color.White,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove) {
            Icon(
                CloseIcon,
                contentDescription = "Remove ${displayUrl(url)}",
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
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
