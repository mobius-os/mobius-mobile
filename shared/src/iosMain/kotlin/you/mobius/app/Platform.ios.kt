package you.mobius.app

import androidx.compose.runtime.Composable

@Composable
internal actual fun SystemBackHandler(onBack: () -> Unit) = Unit

internal actual val ASKS_AI_CONSENT = true
