package you.mobius.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

enum class ServerKind { Production, Custom, Fake }

/** Which account server the app talks to. Only debug builds can change it. */
data class ServerSettings(
    val kind: ServerKind = ServerKind.Production,
    val customUrl: String = "",
    val fake: FakeServerConfig = FakeServerConfig(),
) {
    val label: String
        get() = when (kind) {
            ServerKind.Production -> displayUrl(MOBIUS_BASE_URL)
            ServerKind.Custom -> displayUrl(customUrl)
            ServerKind.Fake -> "Fake server"
        }
}

private const val SERVER_KIND_KEY = "debug_server_kind"
private const val SERVER_URL_KEY = "debug_server_url"
private const val FAKE_WORKSPACES_KEY = "debug_fake_workspaces"
private const val FAKE_FAILURE_KEY = "debug_fake_failure"
private val FakeWorkspaceCounts = listOf(0, 1, 3)

fun KeyValueStore.loadServerSettings(): ServerSettings {
    val fake = FakeServerConfig()
    return ServerSettings(
        kind = ServerKind.entries.firstOrNull { it.name == getString(SERVER_KIND_KEY) } ?: ServerKind.Production,
        customUrl = getString(SERVER_URL_KEY).orEmpty(),
        fake = FakeServerConfig(
            workspaces = getString(FAKE_WORKSPACES_KEY)?.toIntOrNull() ?: fake.workspaces,
            failure = FakeFailure.entries.firstOrNull { it.name == getString(FAKE_FAILURE_KEY) } ?: fake.failure,
        ),
    )
}

fun KeyValueStore.saveServerSettings(settings: ServerSettings) {
    putString(SERVER_KIND_KEY, settings.kind.name)
    putString(SERVER_URL_KEY, settings.customUrl)
    putString(FAKE_WORKSPACES_KEY, settings.fake.workspaces.toString())
    putString(FAKE_FAILURE_KEY, settings.fake.failure.name)
}

/** The base URL for [ServerSettings.kind] Custom, or production when it isn't a valid address. */
internal fun ServerSettings.baseUrl(): String =
    if (kind == ServerKind.Custom && isValidUrl(customUrl)) normalizeUrl(customUrl) else MOBIUS_BASE_URL

@Composable
internal fun DeveloperSettingsDialog(
    settings: ServerSettings,
    onSave: (ServerSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var edited by remember { mutableStateOf(settings) }
    val customUrlValid = edited.kind != ServerKind.Custom || isValidUrl(edited.customUrl)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Developer settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SectionTitle("Account server")
                Choice("mobius.you", edited.kind == ServerKind.Production) {
                    edited = edited.copy(kind = ServerKind.Production)
                }
                Choice("Custom address", edited.kind == ServerKind.Custom) {
                    edited = edited.copy(kind = ServerKind.Custom)
                }
                if (edited.kind == ServerKind.Custom) {
                    OutlinedTextField(
                        value = edited.customUrl,
                        onValueChange = { edited = edited.copy(customUrl = it) },
                        placeholder = { Text("https://dev.example.com") },
                        isError = !customUrlValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                    )
                }
                Choice("Fake server", edited.kind == ServerKind.Fake) {
                    edited = edited.copy(kind = ServerKind.Fake)
                }
                if (edited.kind == ServerKind.Fake) {
                    SectionTitle("Workspaces")
                    FakeWorkspaceCounts.forEach { count ->
                        Choice("$count", edited.fake.workspaces == count) {
                            edited = edited.copy(fake = edited.fake.copy(workspaces = count))
                        }
                    }
                    SectionTitle("Failure")
                    FakeFailure.entries.forEach { failure ->
                        Choice(failure.label, edited.fake.failure == failure) {
                            edited = edited.copy(fake = edited.fake.copy(failure = failure))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(edited) }, enabled = customUrlValid) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

/** The fake server's sign-in page, as a dialog: each button is one way the sign-in can end. */
@Composable
internal fun FakeAuthDialog(sheet: FakeAuthSheet) {
    val request = sheet.request ?: return
    AlertDialog(
        onDismissRequest = { request.complete(FakeAuthAnswer.Cancel) },
        title = { Text("Fake sign-in") },
        text = {
            Column {
                Text("Sign in as Test User (test@example.com)?")
                TextButton(onClick = { request.complete(FakeAuthAnswer.Deny) }) { Text("Deny (access_denied)") }
                TextButton(onClick = { request.complete(FakeAuthAnswer.WrongState) }) { Text("Return a wrong state") }
            }
        },
        confirmButton = {
            TextButton(onClick = { request.complete(FakeAuthAnswer.Approve) }) { Text("Continue") }
        },
        dismissButton = {
            TextButton(onClick = { request.complete(FakeAuthAnswer.Cancel) }) { Text("Cancel") }
        },
    )
}
