# PocketPilot

PocketPilot is a Kotlin and Jetpack Compose Android assistant. Type or speak a goal to open an app, navigate its controls or prepare a draft. **Show** highlights a target. **Do** can perform actions, with confirmation for sensitive operations and every custom backend proposal.

## Version 3.0.0

The visual agent uses Android Accessibility and local ML Kit text recognition. When configured, a private HTTPS backend can propose one action and verify it against a fresh screenshot. The backend is disabled by default and must be provided separately.

- [Backend API and setup](VISUAL_BACKEND.md)
- [Project status and testing limits](PROJECT_STATUS.md)
- [Earlier device test results](DEVICE_TEST_2.5.md)

## Build and check

Use JDK 17 and Android SDK 36. Set ANDROID_HOME or configure the SDK path in local.properties. Run from the repository root on macOS or Linux.

~~~sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
~~~

On Windows use the included gradlew.bat wrapper. The debug APK is generated in app/build/outputs/apk/debug/. Android 9 or later is required. Automatic screenshots require Android 11 or later.

## Try the agent

Enable the overlay and accessibility service in PocketPilot settings. Start in Show mode with a non-sensitive test app. Use the floating microphone or enter a goal and select **Run with agent**. Tap the square Stop button to cancel.

Screenshots and extracted text may contain personal information. Use only trusted endpoints and explicitly selected test apps. The custom backend client has no production authentication yet. Voice and Scan have separate provider settings. See the backend guide before enabling screen sharing.
