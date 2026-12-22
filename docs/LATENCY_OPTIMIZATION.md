# PocketPilot 4.0 Latency Optimization & Instrumentation

## Baseline (PocketPilot 2.5 on Samsung Galaxy M52)

From `DEVICE_TEST_2.5.md` (small sample, 6 tasks):

| Task | 2.5 Result | 2.5 Latency | Root Cause Identified | 4.0 Engineering Fix |
| --- | --- | --- | --- | --- |
| Open Calculator | Passed | 2,850 ms | Local launch + settle | Preserved local fast path |
| Open Clock | Passed | 1,060 ms | Local launch + settle | Preserved local fast path |
| Calculate 23 + 19 | **Failed** | 12,750 ms | Samsung Calculator uses custom keypad buttons instead of standard `EditText` text injection | Added generalizable keypad planner (`SkydivePlanner.planLocalKeypad` + backend Tier-0 `LocalDeterministicProvider`) |
| Tap number 7 | **Failed** | Approval expired | Full-screen fingerprint + top-region check invalidated approval on harmless cursor/status changes | Added target-scoped `OutcomeVerifier.revalidateApprovedTarget` with non-content diagnostic codes |
| Open Settings | Passed | **11,024 ms** | `"settings"` in `AppPlaybooks.generalSections` intercepted `"open settings"` before exact app launch, causing AI fallback | Exact installed app launch now runs before standalone in-app section heuristics |
| Open Clock → Stopwatch | Passed | **23,280 ms** | `"clock"` missing from `AppPlaybooks`; final verification waited on 13,630 ms AI call | Added Samsung + Google Clock playbooks, `"navigate to"` parsing, and local selected-tab completion |

## PocketPilot 4.0 Engineering Targets

- Local deterministic tasks: **< 100 ms** planning (p95)
- Simple AI reasoning step: **< 1,500 ms**
- Visual AI step: **< 2,000 ms**
- 5-step workflow: **< 8,000 ms**

> **Measurement Status**: Automated backend tests and unit tests verify the local fast paths, combined verify+plan protocol, and instrumentation. **Physical Samsung Galaxy M52 re-measurement on PocketPilot 4.0 has not yet been executed in this container** because no Android SDK/device bridge is attached here. Do not treat the engineering targets above as measured device results until `Measure-Agent.ps1` is run on the phone.

## Key Optimizations Implemented in 4.0

1. **Zero-AI Local Fast Paths (Android + Backend Tier-0)**:
   - Exact installed app launches (`Open Settings`), compound Clock navigation (`Open Clock and navigate to Stopwatch`), and keypad expressions (`Calculate 23 + 19`) execute locally without network or LLM round-trips.
2. **Combined Verify + Plan Round-Trips**:
   - Post-action verification and next-step planning execute in a single `/step` HTTP call (`phase: "verify"`), halving network and inference overhead on multi-step workflows.
3. **HTTP Keep-Alive & Reduced Payload Footprint**:
   - Android `VisualEngine` reuses persistent keep-alive connections (`Connection: keep-alive`), caps OCR lines (60), trims control labels, and reuses cached 15-minute access tokens without re-authenticating per step.
   - Backend HTTP server configures `keepAliveTimeout = 65000ms` and `headersTimeout = 66000ms`.
4. **Tiered Provider Routing & Short-TTL Safe Cache**:
   - Tier-0 local (<10 ms) → Tier-1 fast structured model → Tier-2 multimodal vision (only when visual evidence or recovery is required).
   - 8-second in-memory plan cache for identical read-only `(session, screenDigest, goal, phase)` requests.

## Instrumented Metrics (`Measure-Agent.ps1` & `GET /metrics`)

Both Android (`PocketPilotMetric` logcat tags) and Backend (`GET /metrics` JSON) record **numeric-only** timings (no user goals, OCR text, or screen content):

1. `screen_capture_ms`
2. `accessibility_ms`
3. `ocr_ms`
4. `local_plan_ms`
5. `network_ms`
6. `model_inference_ms`
7. `backend_ms`
8. `action_execution_ms`
9. `verification_ms`
10. `total_task_ms`

Run on Windows with ADB connected to Galaxy M52:

```powershell
.\Measure-Agent.ps1
```

Outputs `p50`, `p95`, `min`, `max`, sample counts, task success/failure rate, and `approval_check` diagnostic code frequencies (`ok`, `package_changed`, `sensitive_field`, `click_target_changed`, etc.).
