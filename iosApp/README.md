# iPhone app: making the Xcode project

The app itself is in `shared` (Kotlin, Compose Multiplatform). Gradle builds it as a static framework called
`Shared`, for `iosArm64` (iPhone) and `iosSimulatorArm64` (simulator on an Apple silicon Mac). Xcode only needs a
small wrapper app that shows `MainViewController()`.

## Once, on the Mac

1. Install Xcode, open it once, and accept the licence. Install a JDK 17 or newer (Android Studio brings one).
2. `git clone https://github.com/AnnaH00k/Vancsplora.git` and `cd Vancsplora`
3. Check the framework builds: `./gradlew :shared:linkDebugFrameworkIosSimulatorArm64`

## The Xcode project

1. Xcode > File > New > Project > iOS App. Product name `Vancsplora`, interface SwiftUI, language Swift.
   Save it in this `iosApp` folder.
2. Target > Build Phases > New Run Script Phase, moved above "Compile Sources":
   ```sh
   cd "$SRCROOT/.."
   ./gradlew :shared:embedAndSignAppleFrameworkForXcode
   ```
3. Target > Build Settings:
   - Framework Search Paths: `$(SRCROOT)/../shared/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)`
   - Other Linker Flags: `-framework Shared`
   - User Script Sandboxing: No
4. Replace `ContentView.swift` with:
   ```swift
   import SwiftUI
   import Shared

   struct ComposeView: UIViewControllerRepresentable {
       func makeUIViewController(context: Context) -> UIViewController { MainViewControllerKt.MainViewController() }
       func updateUIViewController(_ controller: UIViewController, context: Context) {}
   }

   struct ContentView: View {
       var body: some View { ComposeView().ignoresSafeArea() }
   }
   ```
5. Run on a simulator first, then on the iPhone (Signing & Capabilities: pick your Apple ID team).

## Good to know

- Trips, places, events and streaming tips are inside the app and work without a server. Weather, live events and
  address search need the server: in a debug build the app looks for it on `localhost`, which on a real iPhone is the
  phone itself, so those parts stay empty until the server runs on Data Dino.
- An Intel Mac simulator would need an `iosX64()` target added in `shared/build.gradle.kts`.
- Don't commit `xcuserdata` or `DerivedData`; they are in `.gitignore`.
