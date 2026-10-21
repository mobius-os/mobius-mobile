package you.mobius.app

import androidx.compose.runtime.Composable

/** Handles the system Back while in composition. iOS has no system Back, so there it does nothing. */
@Composable
internal expect fun SystemBackHandler(onBack: () -> Unit)
