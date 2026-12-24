# iPhone app

The app itself is in `shared` (Kotlin, Compose Multiplatform). Gradle builds it as a static framework called
`Shared`, for `iosArm64` (iPhone) and `iosSimulatorArm64` (simulator on an Apple silicon Mac). The Xcode project in
this folder is only a small wrapper app that shows `MainViewController()`.

## What is here

- `iosApp.xcodeproj`: one app target `iosApp` (product `Vancsplora`, bundle id `tech.hookin.vancsplora`). A Run
  Script phase runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode` before Swift is compiled.
- `iosApp/iOSApp.swift` and `iosApp/ContentView.swift`: put the Compose screen on screen, take in links from
  invitations (`vancsplora://join/CODE`), and hear from Apple about notifications and about moves of the phone that
  started the app.
- `Push.entitlements`: the right to receive notifications. Off unless you turn it on, see below.
- `../.idea/runConfigurations/iosApp.xml`: the **iosApp** run configuration for Android Studio.
- `Info.plist`: `CADisableMinimumFrameDurationOnPhone`, which Compose needs (without it the app stops at launch), the
  `vancsplora` link scheme, what iOS says when it asks about the location, and whether this build can receive
  notifications. Xcode generates the rest.

## Running it

1. Install Xcode, open it once, and accept the licence. Install a JDK 17 or newer (Android Studio brings one).
2. On the iPhone: trust this Mac, then turn on Settings > Privacy & Security > Developer Mode (needs a restart).
3. In Android Studio pick **iosApp** and the phone in the toolbar, then press Run. Or open `iosApp.xcodeproj` in
   Xcode and run from there. The first time, Xcode may need to make a provisioning profile for the phone
   (Signing & Capabilities, team set to your Apple ID).

## Turning notifications on

Without these steps the app builds and signs as before, and says in its settings that this version cannot receive
notifications yet.

1. In the Apple developer account, turn on **Push Notifications** for the identifier `tech.hookin.vancsplora`. This
   needs a paid membership. A key for the server (APNs, `.p8`) is made under Keys. It goes to the server, never in here.
2. In Xcode: target **iosApp** > Build Settings > User-Defined > `VANCSPLORA_ENTITLEMENTS` = `Push.entitlements`. Or for
   one build on the command line: `xcodebuild ... VANCSPLORA_ENTITLEMENTS=Push.entitlements`.
3. Build once with automatic signing, so that Xcode fetches a profile with the new right.

An app put on a phone straight from Xcode gets its address from Apple's **sandbox**, and one exported for registered
phones from **production**. The server has to send to the matching one, or Apple answers `BadDeviceToken`.

## The family's own build

`xcodebuild ... VANCSPLORA_FAMILY=ABCD-EFGH-...` puts the code of `vancsplora people` into the app, and the tour asks
whether the user is one of the people on that list. Give it on the command line only: the project is public, so the code
must not be saved in it.

## TestFlight

The family gets the app through TestFlight, as internal testers: up to 100 people with a role in App Store Connect, and
no review. **Each version works for 90 days**, so upload a new one before that. What people saved stays.

1. Archive, with a build number that was never uploaded before. Put `VANCSPLORA_FAMILY = ABCD-EFGH-...` into a file outside
   the project:
   `xcodebuild -project iosApp.xcodeproj -scheme iosApp -configuration Release -destination generic/platform=iOS
   -archivePath ~/Vancsplora.xcarchive -xcconfig ~/family.xcconfig -allowProvisioningUpdates archive CURRENT_PROJECT_VERSION=2`
2. Open the archive in Xcode, then Distribute App > TestFlight Internal Only.

`iosApp/PrivacyInfo.xcprivacy` tells Apple which system functions the app uses and what it collects. Change it together
with `privacy.html`.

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
