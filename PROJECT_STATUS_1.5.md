# PocketPilot — Project overview and handoff

**Last updated 22 December 2026 · v1.5.0 · Event-Driven Runtime, Outcome Verification, Audio Ducking & Pill Shimmer (Android debug build)**

PocketPilot v1.0.0 upgrades the v0.6.0 foundation into an online-first Android equivalent of ChatGPT Skydive. It combines a Groq API hybrid layer (Whisper STT, structured JSON action planner, and Vision) with local regex/screen-navigation fallbacks, an opt-in Accessibility screen reader/executor, a floating Skydive control bar with highlight overlays, spoken TTS guidance, and human-in-the-loop confirmation with a prominent **STOP** kill switch.

## Product idea

Build a voice- and screen-aware Android assistant inspired by ChatGPT Skydive. Users speak, type, or share/capture a screenshot, pick **Show** (highlight & guide on screen) or **Do** (execute confirmed intents or UI actions), and stay in full control via confirmation prompts and a **STOP** button.

The app keeps a zero-upfront-cost hybrid design: simple commands resolve locally in milliseconds, while ambiguous, Hinglish, and visual screen requests route to your own Groq API key (BYOK, encrypted on-device with Android Keystore).

## Decisions and progress

| Build | Delivered |
|---|---|
| 0.1 | Kotlin and Jetpack Compose project, typed timer validation, editable preview, Clock handoff and timing instrumentation |
| 0.2 | First offline Vosk voice command and a replay benchmark |
| 0.3 | Whole-number timers from one second to 24 hours, spoken numbers and automated range coverage |
| 0.4 | Whole-hour AM/PM alarm previews and Clock integration |
| 0.5 | App launching, local library, routines, communication drafts, screenshot OCR, English and Hindi offline models, floating button and experimental wake phrase |
| 0.6 | Online-first Android speech service, partial and editable transcripts, alternate readings, language selector and exact installed-app name matching |
| **1.0.0** | **Skydive Edition**: restored `INTERNET` + `FOREGROUND_SERVICE_MICROPHONE`, Android Keystore BYOK Groq client (`whisper-large-v3-turbo`, `openai/gpt-oss-20b`, `qwen/qwen3.8-27b`), `GroqVoice` WAV recorder with silence detection, hybrid `SkydivePlanner` (local fast-path + screen-navigation fallback + strict Groq JSON parser), opt-in `PilotAccessibilityService` (UI tree snapshots, password/OTP redaction, Android 11+ screenshot Vision, safe re-queried click/type/scroll/system actions), floating `SkydiveOverlay` top bar + `HighlightOverlayView`, Android `TextToSpeech` guidance, **Show / Do** modes, and Scan **Ask Groq Vision** |
| **1.1.0** | **Live Multi-Step Skydive Agent** (built in parallel with Codex CLI): auto-open matched apps, **Live** hands-free silence-gated continuous voice listener (`LiveVoiceListener.kt`), iterative 8-step Observe → Think → Act agent loop (`planNextAgentStep` + `waitForScreenSettle`), automatic Groq LLM fallback chain (`chatJsonWithFallback`), reversible draft typing + always-confirm sensitive actions (Send/Pay/Delete/Call), and English/Hinglish voice confirmations (`confirm` / `cancel` / `stop` / `haan` / `nahi` / `ruko`) |
| **1.2.0** | **Ultra-Compact, Silent, Low-Latency Skydive** (built in parallel with Codex CLI): removed floating text-chat box for a single ultra-compact voice-only bar, updated fallback models to active Groq IDs (`openai/gpt-oss-120b,qwen/qwen3.8-27b`) + `json_validate_failed` retry, enforced one-way silent execution (no follow-up questions / filler, TTS default `false`), TLS keep-alive, 250 ms circular pre-roll PCM buffer, Whisper command prompt, faster silence cutoffs (`650 ms` Live / `700 ms` Mic), `90 ms` highlight cue, and `220 ms` post-event settle |
| **1.3.0** | **Gemini API + Phone/App UI Intelligence** (built in parallel with Codex CLI): dual-provider `AiRouter` (`GeminiClient` default with `gemini-3.1-flash-lite` planner, `gemini-3.5-flash-lite` audio/vision, `gemini-2.5-flash` fallback, minimal thinking, token counter readout; Groq retained as fallback), `UiTreeRanker` (220-node scan preserving bottom nav/top toolbar behind 100+ feed nodes), `AppPlaybooks` (Instagram, WhatsApp, YouTube, Settings, Chrome, Maps, Spotify, Gmail + 0-token compound app-section navigation), compact `T/M/B` prompt serialization (no raw pixel coords), `resourceId` + descendant-label revalidation, and 1 safe recovery retry with guarded Vision fallback |
| **1.3.1** | **Dynamic Island UI**: jet-black floating capsule anchored top-center (live status dot, compact status label, quick stop/expand badge) expanding into a smooth 26 dp pill squircle with safe add-before-remove view swapping and matching black highlight callout pills |
| **1.4.0** | **2-Button Dynamic Island, Fast Streaming Voice & Local Nav/Chat** (built in parallel with Codex CLI): collapsed the Island to a single pill with **Mic/Live** + **Stop** (plus auto-expanding Confirm/Cancel only for sensitive steps), defaulted to `DO` mode, migrated Gemini defaults to `gemini-2.5-flash` (`thinkingBudget: 0`) with `gemini-3.1-flash-lite,gemini-3.5-flash-lite` fallbacks, switched default Live STT to continuous Android streaming `SpeechRecognizer` (0 STT tokens, ~200–350 ms partials, cloud STT fallback), added 0-token standalone in-app nav (`"open reel section"`, `"go back to reel section"` with bounded Back recovery), local multi-step chat drafting (`"open WhatsApp and open Aditya chat, say hi"` + confirmed Send), and comma-normalized/descendant-label accessibility revalidation |
| **1.5.0** | **Skydive Runtime Reliability, Audio Ducking & Pill Polish** (aligned & built in parallel with Codex CLI after REA MCP analysis of Windows Skydive): added pure-Kotlin `ScreenSettler` (debounced `TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED` / `TYPE_VIEW_CLICKED`, self-package filtered), `ScreenSnapshot.screenFingerprint()`, `OutcomeVerifier` (post-action verification for App/Click/Type/Scroll/System), `AgentRuntime` state machine + repeated-state loop guard (`"Screen unchanged — stopped"`), guarded retry rules (never auto-retry sensitive actions), idempotent `AudioFocusManager` (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, matching Skydive's `dictation-ducking.exe`) across `OnlineVoice` / `GroqVoice` / `LiveVoiceListener`, hardware-composited `setWorking(Boolean)` pill shimmer (matching `TaskWorkingTitle.xaml`), and slide-in Confirm drawer animation (matching `NoticePill.xaml`) |

## What the current app does

- **Pilot** supports typed or spoken commands in `en-IN`, `en-US`, or `hi-IN`. With a Groq API key saved and **Use Groq Whisper voice** enabled, speech records 16 kHz mono WAV with silence detection and transcribes via Groq Whisper; otherwise it falls back to Android's speech service. Local rules execute fast with zero API calls; unmatched requests route to Groq AI when a key is configured.
- **Skydive Bar (Overlay)** floats over any app with **Show / Do** toggles, **Mic**, **See** (UI tree + optional Vision), text input, **Minimize** to bubble, **Confirm / Cancel** for `Do` actions, and a red **STOP** kill switch.
- **Show mode** highlights the target UI control with a glowing border and callout pill (`FLAG_NOT_TOUCHABLE` so you tap right through it) and optionally speaks the instruction via Android TTS.
- **Do mode** prefers existing Android Intents and uses allowlisted, re-queried accessibility actions (`ACTION_CLICK`, `ACTION_SET_TEXT`, scroll swipe, back/home/recents). Calls, SMS, WhatsApp, emails, typing, and sensitive labels (`send`, `pay`, `delete`, `buy`, `confirm`, etc.) force confirmation.
- **Scan** keeps local ML Kit OCR (Latin + Devanagari) and adds **Ask Groq Vision** for screenshot Q&A and action extraction.
- **Library** stores notes, reminders, file bookmarks, pinned commands, and named routines.
- **Settings** provides **Groq API (BYOK)** (masked key input, Save, Test, Clear, configurable STT/LLM/Vision model IDs), **Skydive Control & Permissions** (live Overlay & Accessibility status, Start/Stop service, TTS toggle, Confirm every Do step toggle), history toggle, and Clear local data (also wipes Keystore key).

## Verification

- **Command:** `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug` (with `ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk`)
- **Result:** `BUILD SUCCESSFUL in 50s` (exit code 0)
- **Unit tests:** **68 passed**, 0 failed, 0 errors
  - `AgentLoopTest`: 12 passed (1 new repeated-state loop test)
  - `AudioFocusManagerTest`: 4 passed (new Track B)
  - `ClockParserTest`: 3 passed
  - `CommandsTest`: 7 passed
  - `OutcomeVerifierTest`: 7 passed (new Track A)
  - `PhoneUiIntelligenceTest`: 14 passed
  - `ScreenSettlerTest`: 4 passed (new Track A)
  - `SkydivePlannerTest`: 13 passed
  - `TimerParserTest`: 3 passed
  - `TimerRangeTest`: 1 passed
- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (version `1.5.0`, `versionCode = 13`)
- **Galaxy M52 (`SM_M526B`) install & launch:** Paired over wireless ADB and updated in-place to v1.5.0 (`versionCode=13`, `versionName=1.5.0`) via `adb install -r` (Keystore API keys and permissions preserved; cold launch `Status: ok`, `2239 ms`, zero `AndroidRuntime:E` crashes in logcat).
- **Previous lint (v1.3.1):** 0 errors, 93 warnings, 1 hint (`app/build/reports/lint-results-debug.html`); not re-run for v1.5.0.
- **Previous CodeRabbit CLI review (v1.0.0):** 0 critical, 2 major, 10 minor, 6 unverified; not re-run for v1.5.0.

## Quick-start on Galaxy M52 (SM-M526B)

1. **Install APK** via wireless ADB (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. **Enable permissions** in PocketPilot → **Settings → Skydive Control & Permissions**:
   - Grant **Display over other apps** (Overlay).
   - Enable **PocketPilot Skydive Screen Assistant** in Android Accessibility Settings.
   - Allow **Microphone** (and **Notifications** if using reminders/FGS notifications) when prompted.
3. **Add your Groq API key** in **Settings → Groq API (BYOK)**:
   - Paste your `gsk_...` key, tap **Save Key**, then **Test** to confirm connectivity.
   - Verify or adjust model IDs if Groq updates them (`whisper-large-v3-turbo`, `openai/gpt-oss-20b`, `qwen/qwen3.8-27b`).
4. **Try Skydive**:
   - Tap **Skydive Bar** from the Pilot tab (or Settings).
   - Switch to another app (e.g. Settings or YouTube), tap **Show** and say *"Show search"* or *"What's on my screen?"* (**See** button).
   - Switch to **Do** and try *"Scroll down"*, *"Tap search"*, or *"Type lo-fi music in search"*, confirming the step in the bar. Tap **STOP** anytime to halt.

## Developer map

- `MainActivity.kt` — lifecycle, permissions, sharing, action confirmation, and Accessibility/Overlay Settings launchers.
- `PilotUI.kt` & `PilotState.kt` — Compose screens (Pilot, Scan, Library, Settings), Groq BYOK state, Ask Groq Vision, and command coordination.
- `SecretStore.kt` — Android Keystore (`AES/GCM/NoPadding`) encryption for the Groq API key and model/preference helpers.
- `GroqClient.kt` & `GroqVoice.kt` — `HttpURLConnection` Groq client (`/models`, `/audio/transcriptions`, `/chat/completions`) and 16 kHz PCM/WAV recorder with RMS silence detection.
- `SkydiveModels.kt` & `SkydivePlanner.kt` — pure-Kotlin screen snapshot/step models, OTP/password redaction, local fast-path + screen-navigation fallback, strict Groq JSON parser, and safety confirmation enforcement.
- `PilotAccessibilityService.kt` — opt-in UI-tree capture, Android 11+ screenshot Base64 capture, and re-queried click/type/scroll/system actions.
- `SkydiveOverlay.kt` & `SkydiveSpeaker.kt` — floating top control bar, collapsed bubble, non-touchable highlight overlay, and Android TTS wrapper.
- `PilotService.kt` — foreground service coordinating Skydive overlay, voice capture, planner, accessibility executor, and **STOP** kill switch.
- `OnlineVoice.kt` — Android `SpeechRecognizer` fallback.
- `Commands.kt`, `ClockCommand.kt`, `TimerCommand.kt` — deterministic rule-based parsers.
- `Platform.kt` — Android intents (with `FLAG_ACTIVITY_NEW_TASK` when called from a service), private storage, and reminder scheduling.
- `ScreenReader.kt` — local ML Kit OCR (Latin & Devanagari) and text suggestions.
- Source: `app/src/main/java/app/pocketpilot`. Tests: `app/src/test/java/app/pocketpilot`.

Use JDK 17, Android SDK 36, and the included Gradle wrapper (`minSdk = 28`, `targetSdk = 36`, package ID `app.pocketpilot`).

~~~powershell
$env:ANDROID_HOME = (Join-Path $env:LOCALAPPDATA 'Android/Sdk')
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
~~~

## Notes & known risks

- **Groq free tier limits:** Keep local fast-path enabled and use Vision on demand (avoid continuous screen polling).
- **Model IDs:** Kept editable in Settings in case Groq deprecates or renames a model.
- **Google Play policy:** Cross-app `AccessibilityService` execution is restricted on Play Store; this build targets sideloaded personal pilot testing on the M52.
- **Historical files:** Previous v0.6.0 APK and source archive remain under `../outputs/`.
