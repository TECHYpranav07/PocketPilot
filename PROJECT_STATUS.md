# PocketPilot 4.1.0 stabilization

Local verification passed for 101 Android tests, debug APK assembly, 13 backend tests, TypeScript compilation and loopback health. Lint reported 0 errors, 90 warnings and 1 hint. The APK signing certificate matches the 2.5.0 update. Phone testing, HTTPS pairing and model inference remain pending.

See [deployment](docs/DEPLOYMENT.md). The 4.0 record below is historical.

# PocketPilot 4.0.0 | Zero-Budget Visual Intelligence Agent

PocketPilot 4.0 upgrades the native Kotlin/Compose Android app with a complete, zero-budget (`₹0`), provider-independent TypeScript/Node.js Visual Intelligence Backend (`/backend`), durable SQLite device-pairing authentication, unified Accessibility + OCR + Visual screen fusion, and targeted fixes for every real-device failure found in `DEVICE_TEST_2.5.md`.

[Backend setup](backend/README.md) · [Architecture](docs/ARCHITECTURE.md) · [Security](docs/SECURITY.md) · [Deployment](docs/DEPLOYMENT.md) · [Latency](docs/LATENCY_OPTIMIZATION.md) · [Testing](docs/TESTING.md) · [2.5 handoff](PROJECT_STATUS_2.5.md) · [2.5 device results](DEVICE_TEST_2.5.md)

## Implemented in 4.0

- **Visual Intelligence Backend (`/backend`)**:
  - Express 5 + TypeScript server running on port `3000` with `GET /health`, `GET /metrics`, `POST /step`, and Option 3 device-pairing auth endpoints (`/auth/bootstrap`, `/auth/pair-code`, `/auth/pair`, `/auth/token`, `/auth/revoke`, `/auth/devices`).
  - Durable SQLite (`node:sqlite`) storage for paired devices, salted `scrypt`-hashed rotating refresh tokens (with replay auto-revocation), 5-minute single-use pairing codes, and instant token revocation.
  - Provider-independent reasoning layer: Tier-0 `LocalDeterministicProvider`, self-hosted `OpenAiCompatibleProvider` (Ollama / llama.cpp / vLLM), optional server-side `GeminiInteractionsProvider` (`store: false`, gated by `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER`), and `MockReasoningProvider`.
  - Unified Accessibility + OCR spatial fusion, prompt-injection sanitization, fail-closed sensitive screen & JPEG validation, loop prevention, replay rejection (`409`), and backward-compatible capability negotiation.
- **Android Client Upgrades (`/app/src/main/java/app/pocketpilot/`)**:
  - Fixed `Open Settings` 11s AI fallback by prioritizing exact installed app launches over standalone in-app section heuristics (`SkydivePlanner.kt`, `AppPlaybooks.kt`).
  - Fixed `Open Clock and navigate to Stopwatch` 23s workflow by adding Samsung + Google Clock playbooks and local selected-tab completion.
  - Fixed `Calculate 23 + 19` failure via generalizable keypad sequencing (`SkydivePlanner.planLocalKeypad`) and result verification.
  - Fixed spurious `Tap number 7` approval expiration with target-scoped `OutcomeVerifier.revalidateApprovedTarget` and non-content `approval_check` diagnostic logs.
  - Added Android Keystore pairing credentials (`SecretStore.kt`), Bearer auto-refresh & revocation client (`VisualEngine.kt`), Settings pairing UI (`PilotUI.kt`), 5-turn conversational meta follow-ups (`GoalSession.kt`), and 10-metric telemetry (`PilotService.kt`, `Measure-Agent.ps1`).

## Verification Status

- **Backend TypeScript build, lint & automated suite**: Verified in workspace (`tsc --noEmit` 0 errors, `npm run build` succeeded, `12/12` automated backend & auth tests passing).
- **Android unit tests & APK build**: Added 7 new 4.0 unit tests in `PocketPilotV4Test.kt` alongside the 91 existing tests. **Not executed in this Linux container** because JDK 17 and Android SDK 36 are not installed here.
- **Physical Samsung Galaxy M52 benchmarks**: Pending installation of the 4.0 debug APK and execution of `.\Measure-Agent.ps1` on-device.

## Build

- **Backend**: `npm install && npm run lint && npm test && npm run build && npm start` (Node.js 22+).
- **Android**: JDK 17 + Android SDK 36 → `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
