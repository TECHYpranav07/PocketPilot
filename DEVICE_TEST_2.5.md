# PocketPilot 2.5.0 on Galaxy M52

On 22 December 2026, wireless ADB confirmed SM-M526B. Android rejected the first APK because its signature differed from the installed build. Rebuilding with the default Android user profile allowed an in-place update from 1.5.0. The APK in outputs is the installed build. Its SHA-256 digest is ABBF6C4926DA49E2C991008CE03CA5CA0772A0BB6F53E429FF077CC429EB4FC8.

## Typed tasks

ADB entered each command through Run with agent. Outcomes were checked independently against foreground activity, visible controls or overlay messages. No messages were sent and no stopwatch started.

| Command | Result | Agent time |
|---|---|---:|
| Open Calculator | Correct foreground package | 2,849 ms |
| Open Clock | Correct foreground package | 1,057 ms |
| Open Calculator and type 23 plus 19 | Calculator opened but expression remained blank after one retry | 12,748 ms |
| Tap 7 | Correct button proposed. Approval expired after confirmation. No digit entered | 77 ms excluding approval |
| Open Settings | Correct foreground package after one retry | 11,024 ms |
| Open Clock and go to Stopwatch | Stopwatch selected with Start visible | 23,280 ms |

Four of six requested outcomes succeeded. Three of three launches succeeded and one of three requests involving controls succeeded. Each task ran once so these results describe the session only. The Settings check verified the foreground app only.

## Timings

Filtered timing log from the app process. Agent time starts after command submission and excludes user confirmation waits. It measures return from the loop, including failures. It excludes ADB typing and initial UI handoff. Nearest-rank p95 equals the maximum for these small samples.

| Metric | Samples | p50 | p95 |
|---|---:|---:|---:|
| Agent loop | 6 | 2,849 ms | 23,280 ms |
| Local planning | 4 | 4 ms | 20 ms |
| AI planning | 8 | 4,639 ms | 13,630 ms |

The UI reported Gemini ready. The generic parser records groq-agent for AI decisions regardless of provider. These logs cannot independently establish provider or model. The vision flag records a capture attempt and does not prove image transmission.

## Priorities

1. Check the exact requested tab locally after navigation. The final AI planning call for Stopwatch took 13,630 ms. A local completion check could avoid that call where state is clear.
2. Capture non-content diagnostics for approval expiry. Test whether the window, header, editable field or fingerprint changed. Preserve checks against stale or sensitive actions.
3. Route exact app launches before navigation heuristics. Check why Settings used AI and a retry.
4. Test keypad input separately from editable fields. Only mark successful input after checking the expression.
5. Repeat the commands before drawing conclusions about typical latency. Social apps, recipient selection and message drafts remain untested.
