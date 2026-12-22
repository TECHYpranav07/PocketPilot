# PocketPilot 4.0 Architecture

PocketPilot 4.0 combines a native Kotlin/Jetpack Compose Android agent with a zero-budget, provider-independent Node.js/TypeScript Visual Intelligence Backend.

## System Priorities

1. **Zero Budget (₹0)** — Fully operable without mandatory cloud billing, paid API subscriptions, or credit card registration.
2. **Intelligence** — General-purpose screen understanding across unfamiliar Android applications via Accessibility + OCR + Visual reasoning.
3. **Reliability** — Verified outcomes, target-scoped confirmation safety, loop detection, and bounded recovery.
4. **Latency** — Tiered execution favoring on-device deterministic reasoning first (<25 ms), fast structured reasoning second, and multimodal vision only when visual evidence is needed.

## End-to-End Request Flow

```text
User Voice / Text Goal
        │
        ▼
[Android: GoalSession] ── resolves short-term follow-ups ("repeat", "wapas jao")
        │
        ▼
[Android: SkydivePlanner (Local Tier-0)]
  ├── Exact installed app launches ("Open Settings", "Open Clock")
  ├── Compound app + tab navigation ("Open Clock and navigate to Stopwatch")
  ├── Generalizable keypad input ("Calculate 23 + 19")
  ├── Toggle grounding, Hinglish navigation, direct OCR tap
  └── If resolved locally → Execute → OutcomeVerifier → Done (<50 ms)
        │ (if general reasoning or unfamiliar UI needed)
        ▼
[Android: VisualEngine + VisualProtocol]
  ├── Fail-closed privacy filter (blocks password/OTP/card/systemui)
  ├── Accessibility snapshot + ML Kit OCR + scaled JPEG screenshot
  ├── Bearer 15-min access token (auto-refreshed via rotating Keystore token)
  └── HTTPS POST /step (with capability negotiation & 3-turn redacted context)
        │
        ▼
[Backend: Express 5 Visual Intelligence Server]
  ├── AuthStore (SQLite): validates Bearer HMAC token + device revocation
  ├── Rate limiter + Replay protection (duplicate request ID → 409)
  ├── Privacy firewall: blocked packages, sensitive text, JPEG magic bytes
  ├── Unified Screen Fusion: Accessibility + OCR spatial matching + injection filter
  ├── ProviderRouter:
  │     Tier 0: LocalDeterministicProvider (<10 ms, ₹0)
  │     Tier 1: Fast structured model (Local Ollama / OpenAI-compat / Optional Gemini)
  │     Tier 2: Multimodal vision model (recovery / unlabeled icons / visual verify)
  ├── Strict Zod schema validation + grounding + capability downgrade
  └── Returns VISUAL_BACKEND.md v1 JSON { version, id, verified, done, summary, step }
        │
        ▼
[Android: PilotService + PilotAccessibilityService]
  ├── User confirmation (target-scoped OutcomeVerifier.revalidateApprovedTarget)
  ├── Execute click / type / scroll / swipe / back / open app
  ├── ScreenSettler waits for UI stability
  └── OutcomeVerifier verifies actual screen change → Continue, Recover, or Finish
```

## Provider-Independent AI Layer

All backend reasoning implements a single `ReasoningProvider` interface (`/backend/src/providers/types.ts`):

| Provider | File | Cost | Vision | Use Case |
| --- | --- | --- | --- | --- |
| `LocalDeterministicProvider` | `localDeterministic.ts` | ₹0 | No | Keypad math, single-digit tap, exact tab nav, selected-state completion |
| `OpenAiCompatibleProvider` | `openaiCompatible.ts` | ₹0 (self-hosted) | Yes | Ollama (`qwen2.5:3b`, `qwen2.5vl:7b`), llama.cpp, vLLM, LM Studio |
| `GeminiInteractionsProvider` | `geminiProvider.ts` | Free tier (optional) | Yes | Optional server-side Gemini Interactions API (`store: false`, `gemini-3.5-flash-lite` / `gemini-helium`), gated by `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER` |
| `MockReasoningProvider` | `mockProvider.ts` | ₹0 | Yes | Deterministic automated integration & CI tests |

## Storage Boundaries

- **Durable (SQLite via `node:sqlite`)**: Paired devices, salted `scrypt` hashes of rotating refresh tokens, single-use pairing codes, revocation timestamps, and revoked access-token `jti` entries (`backend/src/authStore.ts`).
- **Ephemeral In-Memory Only**: Active task sessions (3-minute TTL, LRU cap 500), recent step history for loop detection, and 8-second safe read-only plan cache (`backend/src/sessionStore.ts`).
- **Never Persisted to Disk**: Raw screenshots, OCR text, screen controls, or user goals.
