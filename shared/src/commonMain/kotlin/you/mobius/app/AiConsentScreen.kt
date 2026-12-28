package you.mobius.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.ai_consent_agree
import you.mobius.app.resources.ai_consent_change
import you.mobius.app.resources.ai_consent_intro
import you.mobius.app.resources.ai_consent_not_now
import you.mobius.app.resources.ai_consent_stop
import you.mobius.app.resources.ai_consent_stop_effect
import you.mobius.app.resources.ai_consent_title
import you.mobius.app.resources.ai_consent_what
import you.mobius.app.resources.ai_consent_what_title
import you.mobius.app.resources.ai_consent_who
import you.mobius.app.resources.ai_consent_who_hosted
import you.mobius.app.resources.ai_consent_who_other
import you.mobius.app.resources.ai_consent_who_title
import you.mobius.app.resources.done
import you.mobius.app.resources.privacy_policy

/**
 * Whether [AiConsentScreen] shows by itself: always in place of a workspace that is [opening], and once
 * after signing in, until the user [putOff] the answer to see their workspaces first.
 */
internal fun AccountState.SignedIn.asksAiConsent(opening: Boolean, putOff: Boolean): Boolean =
    needsAiConsent && (opening || !putOff)

/**
 * Says what a workspace shares with AI companies, and which. Without the user's permission
 * ([agreed] is false) it asks for it; [onRefuse] then means not now. Opened again once they agreed,
 * from the account menu or a workspace's settings (`MobiusNative.openAiSharing()`), it lets them take
 * that back, also with [onRefuse].
 */
@Composable
internal fun AiConsentScreen(agreed: Boolean, onAgree: () -> Unit, onRefuse: () -> Unit, onDone: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val scroll = rememberScrollState()
    SystemBackHandler(if (agreed) onDone else onRefuse)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.screenInsets)
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Column(Modifier.weight(1f).fadeWhileMoreBelow(scroll).verticalScroll(scroll)) {
            Title(stringResource(Res.string.ai_consent_title))
            Paragraph(stringResource(Res.string.ai_consent_intro))
            Heading(stringResource(Res.string.ai_consent_what_title))
            Paragraph(stringResource(Res.string.ai_consent_what))
            Heading(stringResource(Res.string.ai_consent_who_title))
            Paragraph(stringResource(Res.string.ai_consent_who))
            Paragraph(stringResource(Res.string.ai_consent_who_hosted))
            Paragraph(stringResource(Res.string.ai_consent_who_other))
            Paragraph(stringResource(if (agreed) Res.string.ai_consent_stop_effect else Res.string.ai_consent_change))
            TextButton(
                onClick = { uriHandler.openUri(MobiusEnvironment.current.privacyPolicy) },
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(stringResource(Res.string.privacy_policy), color = Lavender, fontSize = 16.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (agreed) {
            StartButton(stringResource(Res.string.done), onClick = onDone)
        } else {
            StartButton(stringResource(Res.string.ai_consent_agree), onClick = onAgree)
        }
        TextButton(onClick = onRefuse, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) {
            Text(
                stringResource(if (agreed) Res.string.ai_consent_stop else Res.string.ai_consent_not_now),
                color = if (agreed) Danger else Color.White,
                fontSize = 16.sp,
            )
        }
    }
}

/**
 * Fades the bottom edge into the black background while [scroll] has more below. Otherwise the text can
 * end neatly above the buttons, and nothing says that more follows, such as the privacy policy link.
 */
private fun Modifier.fadeWhileMoreBelow(scroll: ScrollState) = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val top = size.height - 64.dp.toPx()
        val fade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = top, endY = size.height)
        drawRect(fade, topLeft = Offset(0f, top))
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

@Preview
@Composable
private fun AiConsentScreenPreview() {
    MobiusTheme { AiConsentScreen(agreed = false, onAgree = {}, onRefuse = {}, onDone = {}) }
}
