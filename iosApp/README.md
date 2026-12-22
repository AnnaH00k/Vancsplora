# iPhone app

The app itself is in `shared` (Kotlin, Compose Multiplatform). Gradle builds it as a static framework called
`Shared`, for `iosArm64` (iPhone) and `iosSimulatorArm64` (simulator on an Apple silicon Mac). The Xcode project in
this folder is only a small wrapper app that shows `MainViewController()`.

## What is here

- `iosApp.xcodeproj`: one app target `iosApp` (product `Vancsplora`, bundle id `tech.hookin.vancsplora`). A Run
  Script phase runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode` before Swift is compiled.
- `iosApp/iOSApp.swift` and `iosApp/ContentView.swift`: put the Compose screen on screen.
- `../.idea/runConfigurations/iosApp.xml`: the **iosApp** run configuration for Android Studio.
- `Info.plist`: only `CADisableMinimumFrameDurationOnPhone`, which Compose needs (without it the app stops at launch); Xcode generates the rest.

## Running it

1. Install Xcode, open it once, and accept the licence. Install a JDK 17 or newer (Android Studio brings one).
2. On the iPhone: trust this Mac, then turn on Settings > Privacy & Security > Developer Mode (needs a restart).
3. In Android Studio pick **iosApp** and the phone in the toolbar, then press Run. Or open `iosApp.xcodeproj` in
   Xcode and run from there. The first time, Xcode may need to make a provisioning profile for the phone
   (Signing & Capabilities, team set to your Apple ID).

## Good to know

- **Kotlin stays below 2.5 while this is built on an Intel Mac.** Kotlin 2.5.0 dropped Intel Macs as a host for
  Kotlin/Native. Because `kotlin.native.ignoreDisabledTargets=true`, Gradle would skip the iOS build without an
  error and Xcode would then fail with "task 'embedAndSignAppleFrameworkForXcode' not found". On an Apple silicon
  Mac Kotlin can go back to the latest version.
- Trips, places, events and streaming tips are inside the app and work without a server. Weather, live events and
  address search come from the live server on datadino (`AppConfig.API`), so they need the internet. To use a server
  on this Mac instead, set `AppConfig.LIVE = false` (that only works in the simulator).
- An Intel Mac simulator would need an `iosX64()` target in `shared/build.gradle.kts`. Use the real phone instead.
- Don't commit `xcuserdata` or `DerivedData`; they are in `.gitignore`.
