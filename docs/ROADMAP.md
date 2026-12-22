# PocketPilot Roadmap

## PocketPilot 4.0 (Current)
- Zero-budget (₹0), provider-independent TypeScript/Node.js Visual Intelligence Backend (`/backend`).
- Durable SQLite device pairing (`5-min` single-use codes, `15-min` HMAC Bearer access tokens, salted `scrypt` rotating refresh tokens with replay revocation, Android Keystore AES-256-GCM storage).
- Unified Accessibility + OCR + Visual screen fusion with prompt-injection filtering and capability negotiation (`VISUAL_BACKEND.md` v1 compatible).
- Real-device Galaxy M52 reliability and latency fixes (`Open Settings`, `Open Clock → Stopwatch`, `Calculate 23 + 19` keypad sequencing, target-scoped approval revalidation for `Tap number 7`).
- Short-term 5-turn conversational memory (`repeat`, `go back to what I was doing`, Hinglish follow-ups) and 10-metric instrumentation (`Measure-Agent.ps1` + `GET /metrics`).

## PocketPilot 4.1 (Next — Real-Device Calibration)
- Execute full Samsung Galaxy M52 physical benchmark suite with `Measure-Agent.ps1` and publish verified 4.0 vs 2.5 latency & reliability tables.
- Tune `ScreenSettler` wait windows per transition type (app launch vs keypad tap vs scroll) using real-device logcat percentiles.
- Add end-to-end screenshot diffing on the backend to detect purely visual UI changes (games, Canvas views, WebViews) when Accessibility trees do not update.

## PocketPilot 4.5 (Edge & Offline Intelligence)
- Evaluate quantized on-device multimodal/SLM runtimes (e.g., LiteRT / MediaPipe / ExecuTorch) for zero-network visual understanding on mid-range Android devices.
- Offline bilingual English/Hindi/Hinglish speech recognition fallback when device connectivity drops.
- Automated UI regression harness using Android Instrumentation tests + mock Visual Backend server.
