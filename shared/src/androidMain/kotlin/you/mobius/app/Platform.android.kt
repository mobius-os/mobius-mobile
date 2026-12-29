package you.mobius.app

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
internal actual fun SystemBackHandler(onBack: () -> Unit) = BackHandler(onBack = onBack)

internal actual val ASKS_AI_CONSENT = false
