# PocketPilot 4.0 Testing & Verification Matrix

## 1. Automated Backend Tests (Verified in Container)

Run via `npm test` (`tsx --test backend/tests/*.test.ts`) and `npm run lint` (`tsc -p backend/tsconfig.json --noEmit`):

- **`backend/tests/auth.test.ts`** (4 test cases):
  - Single-use 5-minute pairing codes, expiration rejection, invalid code rejection.
  - 15-minute signed Bearer access tokens, rotating refresh tokens, automatic device revocation on refresh-token replay.
  - Durable SQLite persistence of paired devices, refresh generations, and revocations across simulated server restarts.
  - Full HTTP auth endpoint lifecycle (`/auth/pair-code`, `/auth/pair`, `/auth/token`, `/auth/revoke`, `/step` 401/200 enforcement).
- **`backend/tests/visual_agent.test.ts`** (8 test cases):
  - `VISUAL_BACKEND.md` v1 request/response contract (plan + verify, exact `id` echo, zero unnecessary AI calls).
  - Multi-step Calculator keypad workflow (`Calculate 23 + 19` → taps `2`, `3`, `+`, `1`, `9`, `=` → verifies `42`).
  - Fail-closed sensitive screen blocking (OTP, passwords, credit cards, `com.android.systemui`).
  - Prompt-injection filtering on OCR/labels + rejection of malicious/shell model steps.
  - Accessibility + OCR spatial fusion and strict point grounding (rejects oversized `>1/3` containers and ambiguous overlapping controls).
  - Invalid model JSON fallback, duplicate request ID `409` replay rejection, repeated-action loop guard, and client capability negotiation (`swipe → scroll` downgrade for v1 clients).
  - Transient `429` retry with backoff, per-device rate limiting, JPEG magic-byte validation, and numeric-only `/metrics` reporting.
  - Combined `verify + plan` multi-step recovery and 3-minute session TTL expiration.

## 2. Automated Android Unit Tests (Requires JDK 17 + Android SDK 36)

Existing 91 unit tests across 12 test files are preserved without breaking public APIs, plus new PocketPilot 4.0 test coverage in `app/src/test/java/app/pocketpilot/PocketPilotV4Test.kt`:

- `openSettingsLaunchesInstalledSettingsAppInsteadOfInAppNav`
- `openClockAndNavigateToStopwatchResolvesLocallyWithoutAi`
- `calculatorKeypadExecutes23Plus19LocallyAndVerifies42`
- `targetScopedApprovalToleratesHarmlessUnrelatedChangesAndBlocksUnsafeChanges`
- `goalSessionResolvesMetaFollowUpsAndRespectsPrivacyAndTtl`
- `visualProtocolSupportsV4CapabilitiesSwipeAndOrigin`
- `hinglishLocalNavigationResolvesLocally`

> **Environment Note**: This workspace container does not have JDK 17 or Android SDK 36 installed, so `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` must be executed on a developer workstation with JDK 17 and Android SDK 36.

## 3. Physical Samsung Galaxy M52 Acceptance Checklist

After building and installing the debug APK (`./gradlew :app:assembleDebug`) and starting the backend with HTTPS (e.g., via `cloudflared tunnel --url http://127.0.0.1:3000`):

1. **Pairing**: Mint a 5-minute code (`POST /auth/pair-code`), enter endpoint + code in Settings → *Visual backend · 4.0*, tap **Pair Device**, confirm paired badge appears.
2. **Open Calculator**: Verify local launch & fast settle.
3. **Open Clock**: Verify local launch & fast settle.
4. **Open Settings**: Verify exact Settings app launch (no 11-second AI fallback).
5. **Open Clock and navigate to Stopwatch**: Verify local Clock launch → Stopwatch tab tap → local selected-tab completion without final AI call.
6. **Calculate 23 + 19**: Verify sequential keypad taps (`2`, `3`, `+`, `1`, `9`, `=`) and verified `42` result.
7. **Tap number 7**: Verify confirmation dialog does not falsely expire on status-bar/cursor ticks, while switching apps or moving the target still cancels safely (`approval_check` logged in logcat).
8. **Show vs Do & Privacy**: Confirm Show mode never clicks; rejecting a Do proposal triggers no second POST; switching to a non-allowed app or password screen cancels immediately without uploading a screenshot.
9. **Revocation**: Tap **Unpair & Revoke** (or call `POST /auth/revoke`) and verify subsequent `/step` calls return `401`.
10. **Measure Latency**: Run `.\Measure-Agent.ps1` and record actual `p50`, `p95`, `min`, `max`, and success rate.
