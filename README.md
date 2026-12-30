<p align="center">
  <img src="iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png" width="104" alt="Möbius">
</p>

<h1 align="center">Möbius for Android and iOS</h1>

<p align="center">
  Your apps and AI agents in one self-hosted workspace, now on your phone. The Möbius app opens your existing workspaces from <a href="https://mobius.you">mobius.you</a> on Android and iOS.
</p>

<p align="center">
  <a href="https://mobius.you/"><strong>Start for free</strong></a> ·
  <a href="https://github.com/mobius-os/mobius">Möbius platform</a> ·
  <a href="#running-the-apps">Run the app</a> ·
  <a href="#store-screenshots">Store screenshots</a>
</p>

<table>
  <tr>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_start.png" alt="The start screen with sign-in"></td>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_workspaces.png" alt="The list of your Möbius workspaces"></td>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_workspace.png" alt="A chat asking the agent for a habit tracker"></td>
  </tr>
  <tr>
    <td><strong>Sign in:</strong> one account for every workspace you run.</td>
    <td><strong>Workspaces:</strong> open any of them in a tap.</td>
    <td><strong>Chat:</strong> ask for an app and watch it get built.</td>
  </tr>
  <tr>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_menu.png" alt="The side menu with chats, apps, and projects"></td>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5_store.png" alt="The App Store inside a workspace"></td>
    <td width="33%"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6_files.png" alt="Adding files: upload or pick a recent one"></td>
  </tr>
  <tr>
    <td><strong>Menu:</strong> chats, apps, and projects, a tap away.</td>
    <td><strong>App Store:</strong> give your agent new abilities.</td>
    <td><strong>Files:</strong> upload new ones or pick a recent file.</td>
  </tr>
</table>

### Project structure

This is a Kotlin Multiplatform project targeting Android, iOS.

* [/iosApp](./iosApp/iosApp) contains an iOS application. Even if you’re sharing your UI with Compose Multiplatform,
  you need this entry point for your iOS app. This is also where you should add SwiftUI code for your project.

* [/shared](./shared/src) is for code that will be shared across your Compose Multiplatform applications.
  It contains several subfolders:
  - [commonMain](./shared/src/commonMain/kotlin) is for code that’s common for all targets.
  - Other folders are for Kotlin code that will be compiled for only the platform indicated in the folder name.
    For example, if you want to use Apple’s CoreCrypto for the iOS part of your Kotlin app,
    the [iosMain](./shared/src/iosMain/kotlin) folder would be the right place for such calls.
    Similarly, if you want to edit the Desktop (JVM) specific part, the [jvmMain](./shared/src/jvmMain/kotlin)
    folder is the appropriate location.

### Running the apps

Use the run configurations provided by the run widget in your IDE's toolbar. You can also use these commands and options:

- Android app: `./gradlew :androidApp:assembleDebug`
- iOS app: open the [/iosApp](./iosApp) directory in Xcode (26.2 or later, which Firebase requires) and run it from
  there.

### Running tests

Use the run button in your IDE's editor gutter, or run tests using Gradle tasks:

- Android tests: `./gradlew :shared:testAndroidHostTest`
- iOS tests: `./gradlew :shared:iosSimulatorArm64Test`

### Store screenshots

The Play Store and App Store screenshots in [/fastlane](./fastlane) are generated, not drawn by hand. Each one is a
screen of the app in a phone frame with a caption, at the sizes the stores require (1080×1920 for Play, 1290×2796
and, as `*_medium.png`, 1206×2622 for the App Store, plus Play's 1024×500 feature graphic). They're listed in
[StoreScreenshots.kt](./shared/src/androidHostTest/kotlin/you/mobius/app/StoreScreenshots.kt).

- **Native screens** (start, workspaces, files) are rendered from the Compose code, so they're always up to date:

  ```
  ./gradlew :shared:storeScreenshots
  ```

- **Workspace screens** (chat, side menu, App Store) are web pages inside the app, which can't be rendered that way.
  They're screenshots of the real app, taken on a running Android emulator and iOS simulator and kept in
  [resources/store](./shared/src/androidHostTest/resources/store). Capture them again when the workspace's look
  changes, or before a release, so the store pages show the app as it is:

  ```
  ./gradlew captureWebScreens                      # both platforms
  ./gradlew captureWebScreens -Pplatform=android   # or -Pplatform=ios
  ```

  This relaunches the app on each device, taps through to each screen, captures and crops it, and then updates the
  store screenshots. **Both platforms are switched off for now:** the tap positions and the iOS crop are from before
  the side menu changed, so the script stops before capturing anything. Measure a platform's positions again, then set
  `ANDROID_POSITIONS_CURRENT` or `IOS_POSITIONS_CURRENT` to `true` in the script.

  Before running it:

  - Start an Android emulator (1080×2400) and an iPhone 17 simulator, both with the app installed and signed in to a
    workspace that has a "Habit tracker" chat and the App Store pinned in its side menu. Use a workspace with **only
    sample chats**: the menu capture shows every recent chat title, and it goes into the store listings.
  - Set `WORKSPACE_HOST` to that workspace's address as the app's workspace list shows it, e.g.
    `export WORKSPACE_HOST=alex.mobius.you`.
  - Install [AXe](https://github.com/cameroncooke/AXe), which taps in the iOS simulator:
    `brew install cameroncooke/axe/axe`.

  The taps are at fixed positions for those two devices. If you use other devices, or the side menu changes, a
  capture lands on the wrong screen: update the positions at the top of
  [capture-web-screens.sh](./scripts/capture-web-screens.sh). If a page is still loading in a capture, give it more
  time, e.g. `LOAD_WAIT=12 PAGE_WAIT=6 ./gradlew captureWebScreens`.

  Four of the current captures are edited by hand, and a new capture overwrites them: `android_workspace_menu.png` and
  `ios_workspace_menu.png` have sample chat titles instead of real ones, `android_workspace_store.png` has the new Möbius
  logo in place of the old one, and `ios_workspace_store.png` has no "App Store" title in its header. After each capture,
  check that both menus show only sample chat titles and replace any real one, check that every capture shows the new
  logo, and remove the "App Store" title again until the store is renamed in the workspace.

Look through the images in [/fastlane](./fastlane) before committing them.

## License

[MIT](LICENSE)

---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html)…