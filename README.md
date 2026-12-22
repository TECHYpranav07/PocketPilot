# PocketPilot 4.0

PocketPilot is a native Kotlin and Jetpack Compose Android mobile agent paired with a zero-budget (`₹0`), provider-independent TypeScript/Node.js Visual Intelligence Backend. Speak or type a goal to open apps, navigate unfamiliar UIs, enter keypad expressions, or execute multi-step workflows with verified outcomes and explicit user confirmation.

## What's New in 4.0

- **Zero-Budget Visual Intelligence Backend (`/backend`)**: Unified Accessibility + OCR + Visual screen fusion, Tier-0 instant local reasoning, self-hosted local multimodal support (Ollama `qwen2.5:3b` / `qwen2.5vl:7b`), and optional server-side external provider support.
- **Device-Pairing Authentication**: 5-minute single-use pairing codes, 15-minute HMAC-SHA256 Bearer access tokens, rotating salted `scrypt` refresh tokens persisted in SQLite, Android Keystore AES-256-GCM storage, and instant device revocation.
- **Real-Device Reliability & Latency Fixes**: Generalizable calculator keypad control (`Calculate 23 + 19`), target-scoped approval revalidation (`Tap number 7`), exact installed app launch priority (`Open Settings`), Clock playbooks (`Open Clock and navigate to Stopwatch`), and 5-turn short-term conversational memory.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Visual Intelligence Engine](docs/VISUAL_AGENT.md)
- [Backend Protocol (`VISUAL_BACKEND.md`)](VISUAL_BACKEND.md)
- [Backend Quick Start](backend/README.md)
- [Zero-Budget Deployment Guide](docs/DEPLOYMENT.md)
- [Security & Privacy](docs/SECURITY.md)
- [Latency Optimization & Instrumentation](docs/LATENCY_OPTIMIZATION.md)
- [Testing & Galaxy M52 Acceptance Checklist](docs/TESTING.md)
- [Project Status](PROJECT_STATUS.md) · [Roadmap](docs/ROADMAP.md) · [2.5 Device Results](DEVICE_TEST_2.5.md)

## Quick Start

### 1. Visual Intelligence Backend (Node.js 22+)

```sh
npm install
cp backend/.env.example backend/.env
npm test
npm run dev
```

### 2. Android Application (JDK 17 + Android SDK 36)

Set `ANDROID_HOME` or configure `sdk.dir` in `local.properties`, then run:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

The debug APK is generated in `app/build/outputs/apk/debug/`. Android 9+ is required; automatic screenshots require Android 11+.

## Privacy & Safety

- Screenshots, OCR text, and goals are never logged or stored on disk.
- Sensitive screens (OTPs, passwords, cards, system/permission UIs) are blocked fail-closed on both Android and backend.
- Every backend-proposed action in **Do** mode requires explicit user confirmation; **Show** mode highlights targets without clicking.
