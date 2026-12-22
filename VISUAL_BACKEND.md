# PocketPilot 3.0 | Visual backend protocol v1

Implement a single HTTPS POST endpoint that accepts UTF-8 JSON and returns HTTP 200 with one JSON object. No model-specific SDK is required. The Android app does not host a server. PocketPilot only calls this endpoint after explicit setup in Settings → Visual backend · 3.0. Enter a full URL such as https://visual.example.test/step and a comma-separated list of exact Android package names. The example domain is a placeholder. Start with com.sec.android.app.popupcalculator on the Galaxy M52. Select Enable visual backend. Disable it to edit settings or return to the old agent.

Use a trusted, network-restricted test service with a certificate trusted by Android. The pilot has no backend authentication header. Do not expose an unauthenticated reasoning endpoint publicly. URL credentials, query parameters, fragments, plaintext HTTP and redirects are unsupported. Do not put secrets in paths. The Android client does not forward existing provider credentials. The setting applies to Run with agent and overlay goals. Transcription, the normal review arrow and Scan are separate paths.

## Routing and privacy

1. Local Accessibility actions can finish without a screenshot. Simple literal taps can also resolve through a single OCR line and a unique clickable control. These local steps use local outcome checks.
2. If the agent needs visual reasoning it checks the allowed foreground app and current view, captures one screenshot on Android 11+, masks the top 9%, bottom 4% and reported input method bounds, and uses ML Kit OCR. Screenshots are JPEG at up to 720 pixels wide. The service checks again before sending. It rejects detected private screens, sensitive OCR or goal text, ambiguous windows and changed views. The custom route does not fall back to another cloud planner on errors.
3. This is best-effort filtering. Names, messages, images, notifications, credentials missed by detection and other private data can still appear. An allowed package is permission to share its visible contents during visual tasks. Only use non-sensitive test screens. The package list governs sharing, not every local action. Disable the backend before leaving the test. Stop cancels further actions but cannot recall transmitted data.
4. Keep request bodies, responses, screenshots, OCR, prompts and prior actions out of logs and persistent storage. Treat every screen and prior result as untrusted evidence. Only the user goal defines the task. Use short-lived session memory if needed and expire it even without a completion message. There is no end-session callback. Never treat image text as user approval.
5. Each backend step requires confirmation in Do mode. In Show mode only guidance is shown. A proposed point must map to exactly one clickable control covering less than one third of the display. No unrestricted taps, arbitrary commands or scripts. A stale target, a protected screen, missing evidence or a transport failure stops the task. The client does not replay an uncertain action.

## Sample request

The jpeg value below stands in for a Base64 JPEG without a data URI prefix. All boxes use [left, top, right, bottom] in full-screen coordinates scaled independently to 0–1000 on each axis, origin at top left. Controls are ranked and capped at 30. OCR contains up to 60 lines of up to 160 characters.

~~~json
{
  "version": 1,
  "session": "e769d254-d466-4159-a5a1-398cb5caf405",
  "id": "22524810-2e68-481b-b1c9-130ca3da461e",
  "phase": "plan",
  "mode": "DO",
  "goal": "Enter the number seven using the keypad",
  "package": "com.sec.android.app.popupcalculator",
  "local_change": false,
  "controls": [
    {"id": 7, "label": "7", "click": true, "edit": false, "selected": false, "scroll": false, "box": [40,550,240,640]}
  ],
  "ocr": [{"text": "7", "box": [130,582,152,608]}],
  "jpeg": "<base64>"
}
~~~

Echo the exact id for each response. Do not reuse a response across requests. Return a maximum of 16,384 characters. Connection and read timeouts are 3.5 and 8 seconds. Target under 1.5 seconds per inference and avoid repeated calls when the goal is already met.

~~~json
{"version":1,"id":"22524810-2e68-481b-b1c9-130ca3da461e","done":false,"step":{"type":"click","node_id":7}}
~~~

## After the tap

The app waits for UI events, rechecks Accessibility and obtains a fresh masked JPEG and OCR. The next POST carries the same session, a **new id**, phase "verify", previous describing the dispatched action, local_change reflecting the local check, and the updated screen fields. The server must check the actual expected outcome. A changed screen alone is insufficient. For Calculator, inspect the expression field rather than the keypad. Example final response with an illustrative new id follows.

~~~json
{"version":1,"id":"f9a23b18-741d-48bf-a8c1-c809de324270","verified":true,"done":true,"summary":"Seven entered"}
~~~

If one action succeeded but the task needs another step, return verified true and done false with exactly one new step using the **updated** control IDs. This avoids an extra planning upload. If verification is uncertain, return verified false and done true with no step. The client stops. For a plan that requires no action, return done true and a short factual summary without a step. Never claim an action occurred without evidence.

The client requires both backend verification and local evidence. Changed OCR can supplement generic tap or scroll checks only. It cannot override failed typing, app identity, sensitive actions or toggle checks. Sensitive clicks end the sequence. The agent has a 12-decision limit and a repeated-state guard. Each capture is spaced by at least 550 ms within a visual sequence. A purely graphical change with no local evidence may be rejected.

## Accepted step objects

| Type | Fields | Constraint |
|---|---|---|
| click | node_id | Integer ID of a clickable control |
| point | x, y | Integers from 0 to 1000 mapped to one visible clickable control |
| type | node_id, text | Editable control, nonblank text up to 120 characters |
| scroll | direction | up, down, left or right |
| system | action | back only |
| open | app | Exact unique installed app label, destination package must be allowed |

The app generates its own confirmation labels. A model cannot waive confirmation. For multi-app tests include both source and destination in the list. Start on the test screen before invoking the floating bar. For typed tests use Run with agent, which backgrounds PocketPilot.

## Phone acceptance checklist

- Start with Show mode, test the sample goal, and verify that nothing is tapped.
- Switch to Do, reject one proposal and confirm that no second POST occurs.
- Approve one keypad tap. Compare the resulting screen and phase verify request. Check that the digit appears only once.
- Return a mismatched id, verified false, a timeout and an ambiguous point in separate trials. Expect no further action.
- Switch to a non-allowed app before approval. Expect cancellation. Check that its screenshot is never received.
- Measure timings with the included Measure-Agent.ps1 script. capture_ms includes capture spacing, ocr_ms covers local recognition, backend_ms includes serialization, networking and response validation, and agent_ms excludes approval waits. Component times overlap with planning and should not be added together. Check unsuccessful trials separately.
