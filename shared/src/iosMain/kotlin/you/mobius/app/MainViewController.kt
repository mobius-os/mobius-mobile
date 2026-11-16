package you.mobius.app

import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.NSBundle
import platform.UIKit.UIViewController

// Called by name from Swift (iosApp/ContentView.swift), so it keeps the UIKit-style name.
@Suppress("ktlint:standard:function-naming")
fun MainViewController(): UIViewController {
    useEnvironmentOfThisBuild()
    return ComposeUIViewController { App() }
}

/** `MobiusEnvironment` in Info.plist, from MOBIUS_ENVIRONMENT in the build's xcconfig. */
private fun useEnvironmentOfThisBuild() {
    val name = NSBundle.mainBundle.objectForInfoDictionaryKey("MobiusEnvironment") as? String
    MobiusEnvironment.current = if (name == "staging") MobiusEnvironment.Staging else MobiusEnvironment.Production
}
