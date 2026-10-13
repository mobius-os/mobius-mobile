package you.mobius.app

import androidx.compose.ui.window.ComposeUIViewController

// Called by name from Swift (iosApp/ContentView.swift), so it keeps the UIKit-style name.
@Suppress("ktlint:standard:function-naming")
fun MainViewController() = ComposeUIViewController { App() }
