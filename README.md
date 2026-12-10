# Pocket AI

An Android AI assistant with chat, an encrypted local vault, optional
cross-app automation, and opt-in screen memory. Built with Kotlin, Jetpack
Compose, and Firebase Authentication.

## Requirements

- Android Studio (or JDK 17) and Android SDK 36
- An Android device or emulator running Android 8.0 (API 26) or newer

## Configure

API keys and signing secrets are read from `local.properties` and are never
committed to source control.

```properties
# local.properties
sdk.dir=C\:\\path\\to\\Android\\Sdk

GROQ_API_KEY=...
GEMINI_API_KEY=...
GEMINI_API_KEY_2=...
GEMINI_API_KEY_3=...
GEMINI_API_KEY_4=...
```

Firebase Authentication is configured by `app/google-services.json`. The app
does not use Firestore, Storage, or any Pocket-owned backend; chat, memory,
moods, and the vault stay on the device.

### Release signing (optional)

Add the following to `local.properties` to produce a signed release build:

```properties
RELEASE_STORE_FILE=keystore/release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

Without these, `assembleRelease` still succeeds but emits an unsigned APK.

## Build and test

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:bundleRelease
```

The release build enables R8 and resource shrinking. Current release APK is
about 5.8 MiB. GitHub Actions (`.github/workflows/android.yml`) runs lint,
unit tests, connected tests, and the release bundle on every push.

## Privacy and security

- Accessibility and "display over other apps" are optional; chat works
  without them.
- Screen text is read only while the accessibility service is enabled, and is
  never stored unless the user enables Screen memory.
- Password fields and sensitive apps (banking, password managers, system
  settings) are excluded from capture.
- Chat history, memory, moods, screen history, and the vault are encrypted at
  rest. Android backups are disabled.
- Calls, SMS, links, taps, typing, and calendar changes require explicit
  confirmation before execution.
- Chats and attachments are sent to Groq and Google Gemini to generate
  responses. Screen memory uses Google's embedding API to build a local search
  index. No data is synced to a Pocket server.
- Crash reports go to Firebase Crashlytics (device diagnostics only; no chat
  content or vault data). Full details: [`docs/privacy-policy.md`](docs/privacy-policy.md).
- Signing out keeps the encrypted vault on the device. Deleting the account
  removes the Firebase account and wipes all local Pocket data, including the
  vault.
