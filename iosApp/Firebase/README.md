# Firebase config for iOS push

Put the files from the Firebase console (Project settings → Your apps → iOS app → GoogleService-Info.plist) here:

- `GoogleService-Info.plist` — the production app, bundle ID `you.mobius.app`
- `GoogleService-Info-Staging.plist` — the staging app, bundle ID `you.mobius.app.staging`

The "Copy Firebase Config" build phase copies the one for the build's `MOBIUS_ENVIRONMENT` into the app as
`GoogleService-Info.plist`. Without it the build still works, but has no push (`AppDelegate` skips Firebase).

Firebase also needs the APNs authentication key (.p8, from the Apple Developer account) uploaded under
Project settings → Cloud Messaging → Apple app configuration, for each of the two apps.
