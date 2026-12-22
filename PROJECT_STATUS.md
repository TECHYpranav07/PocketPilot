# PocketPilot 3.0.0 | Visual Intelligence Engine

Android debug build 30. The new agent can ask a custom HTTPS backend for one screen action and verify the outcome using a fresh frame. Local Accessibility and OCR shortcuts limit uploads. The backend is disabled by default. No server, key or public endpoint is bundled.

[Backend contract and setup](VISUAL_BACKEND.md) · [2.5 handoff](PROJECT_STATUS_2.5.md) · [Previous phone results](DEVICE_TEST_2.5.md)

## Implementation

- VisualProtocol.kt defines screen geometry, request IDs, accepted actions, confirmation requirements, OCR matching and outcome checks.
- VisualEngine.kt coordinates short-lived frame capture, OCR, app and window checks, HTTPS and timing.
- PilotService.kt combines local planning with remote steps. The same response can verify an action and suggest the next one. Failed verification stops the task.
- PilotAccessibilityService.kt captures and masks screenshots. PilotUI.kt contains the opt-in controls under Settings.
- VisualProtocolTest.kt uses synthetic controls, OCR boxes and mock JSON. Measure-Agent.ps1 summarizes numeric timing events.

## Limits

Use a trusted private backend with non-sensitive test screens. Full screenshots may contain private information despite filtering. App selection limits screen sharing. Voice and Scan have their own settings. No production authentication is included. Visual points require a unique Accessibility control. Views that change during inference can expire. The phone, live screenshot and OCR behavior, transport interoperability and latency are pending. No device installation was attempted for 3.0.

## Checks

91 unit tests passed including 11 VisualProtocol tests. No failures or skipped tests. Android lint reported 0 errors, 87 warnings, 1 hint. APK signature verified against the 2.5.0 update.

## Build

Use JDK 17 and Android SDK 36. From the project directory run the Gradle wrapper with :app:testDebugUnitTest :app:assembleDebug :app:lintDebug. The minimum Android SDK is 28. The automatic screenshot feature requires Android 11 or later.
