package you.mobius.app

import androidx.compose.runtime.Composable

/** Handles the system Back while in composition. iOS has no system Back, so there it does nothing. */
@Composable
internal expect fun SystemBackHandler(onBack: () -> Unit)

/**
 * Whether the user must agree to sharing data with AI companies ([AiConsentScreen]) before a workspace
 * opens. On iOS, as App Review guideline 5.1.2(i) asks for explicit permission; not on Android.
 */
internal expect val ASKS_AI_CONSENT: Boolean
