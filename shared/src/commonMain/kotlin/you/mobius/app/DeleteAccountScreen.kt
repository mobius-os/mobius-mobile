package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults.buttonColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.account_deleted_body
import you.mobius.app.resources.account_deleted_title
import you.mobius.app.resources.cancel
import you.mobius.app.resources.delete_account_continue
import you.mobius.app.resources.delete_account_data
import you.mobius.app.resources.delete_account_final
import you.mobius.app.resources.delete_account_title
import you.mobius.app.resources.delete_account_workspaces
import you.mobius.app.resources.done

/** Where deleting the account is at, for [DeleteAccountScreen]. */
internal sealed interface DeleteAccountStep {
    /** What deleting means, with [error] if the last attempt failed. */
    data class Intro(val error: AccountError? = null) : DeleteAccountStep

    /** The delete-account page is open. */
    data object Deleting : DeleteAccountStep

    data object Deleted : DeleteAccountStep
}

/**
 * Says what deleting the account means before [onContinue] opens the delete-account page on
 * mobius.you, where the user signs in again and confirms; then that it's done.
 */
@Composable
internal fun DeleteAccountScreen(
    step: DeleteAccountStep,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    SystemBackHandler {
        when (step) {
            is DeleteAccountStep.Intro -> onCancel()
            DeleteAccountStep.Deleting -> Unit
            DeleteAccountStep.Deleted -> onDone()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.screenInsets)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (step == DeleteAccountStep.Deleted) {
                Title(stringResource(Res.string.account_deleted_title))
                Paragraph(stringResource(Res.string.account_deleted_body))
            } else {
                Title(stringResource(Res.string.delete_account_title))
                Paragraph(stringResource(Res.string.delete_account_data))
                Paragraph(stringResource(Res.string.delete_account_workspaces))
                Paragraph(stringResource(Res.string.delete_account_final))
            }
        }
        when (step) {
            DeleteAccountStep.Deleted -> StartButton(stringResource(Res.string.done), onClick = onDone)

            else -> {
                (step as? DeleteAccountStep.Intro)?.error?.let { error ->
                    Text(error.text(), color = Danger, modifier = Modifier.padding(bottom = 12.dp))
                }
                val deleting = step == DeleteAccountStep.Deleting
                Button(
                    onClick = onContinue,
                    enabled = !deleting,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
                    shape = ControlShape,
                    colors = buttonColors(
                        containerColor = Danger,
                        contentColor = Color.Black,
                        disabledContainerColor = Danger.copy(alpha = 0.4f),
                        disabledContentColor = Color.Black.copy(alpha = 0.6f),
                    ),
                ) {
                    if (deleting) {
                        CircularProgressIndicator(
                            color = Color.Black,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Text(
                            stringResource(Res.string.delete_account_continue),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                    }
                }
                TextButton(
                    onClick = onCancel,
                    enabled = !deleting,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT),
                ) {
                    Text(stringResource(Res.string.cancel), color = Color.White, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) {
    Text(text, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun Paragraph(text: String) {
    Text(text, color = DimText, fontSize = 16.sp, lineHeight = 24.sp, modifier = Modifier.padding(bottom = 12.dp))
}

@Preview
@Composable
private fun DeleteAccountScreenPreview() {
    MobiusTheme { DeleteAccountScreen(DeleteAccountStep.Intro(), onContinue = {}, onCancel = {}, onDone = {}) }
}
