# Protocol update in 4.1

Android requires a paired access token before posting a frame and rechecks screen state after refresh. Context is limited to follow-ups and the current package. The backend returns succeeded=false for blocked or unsuccessful decisions even when done=true. A successful intermediate response indicates that a proposal is available. Upgrade both ends together because older servers can omit succeeded. Production disables /auth/bootstrap.

# PocketPilot 4.0 | Visual backend protocol v1 (with 4.0 extensions)

PocketPilot 4.0 ships a complete, zero-budget (`₹0`) reference Visual Intelligence Backend in `/backend` that implements protocol `version: 1` while remaining backward-compatible with PocketPilot 3.0 clients.

## Setup & Authentication (Option 3 — Device Pairing)

PocketPilot 4.0 replaces unauthenticated testing with **short-lived session tokens via device pairing**:

1. Start the backend locally (`npm run dev` on port `3000`) or behind a free HTTPS tunnel (`cloudflared tunnel --url http://127.0.0.1:3000`).
2. Mint a single-use 5-minute pairing code with `POST /auth/pair-code` (header `X-Admin-Secret`).
3. In Android **Settings → Visual backend · 4.0**, enter the HTTPS endpoint (e.g. `https://<host>/step`), allowed package names (e.g. `com.sec.android.app.popupcalculator,com.sec.android.app.clockpackage`), and the 6-character pairing code, then tap **Pair Device**.
4. Android stores the `device_id`, 15-minute `access_token`, and rotating `refresh_token` in **Android Keystore (AES-256-GCM)**, automatically attaches `Authorization: Bearer <access_token>` to `POST /step`, refreshes tokens via `POST /auth/token`, and supports instant revocation via **Unpair & Revoke** (`POST /auth/revoke`).

Plaintext HTTP, URL credentials, query parameters, fragments, and redirects remain unsupported on Android. The backend is disabled by default until paired and enabled.

## Routing and privacy

1. Local Accessibility actions (app launch, compound app navigation, calculator keypad sequences, toggles, Hinglish navigation) finish on-device without a screenshot whenever unambiguous.
2. When visual reasoning is required, Android verifies the allowed foreground package and view stability, masks the top 9%, bottom 4%, and IME keyboard bounds, captures a JPEG (up to 720px wide), runs local ML Kit OCR, and re-checks for private screens before uploading.
3. The backend enforces a second fail-closed privacy check: blocked system/auth packages, passwords, OTPs, PINs, card numbers, and invalid JPEG headers are rejected immediately.
4. Raw screenshots, OCR text, controls, and goals are never logged or persisted to disk. Ephemeral task session state expires in memory after 3 minutes. Prompt-injection strings inside screen controls or OCR are filtered before reaching any reasoning model.
5. Every backend step requires explicit user confirmation in **Do** mode (validated via target-scoped `OutcomeVerifier.revalidateApprovedTarget`). In **Show** mode only guidance is highlighted.

## Request Contract (`POST /step`)

All boxes use `[left, top, right, bottom]` scaled to `0..1000`. Controls are capped at 30; OCR lines at 60. PocketPilot 4.0 adds optional backward-compatible fields `capabilities`, `context_turns`, and `allowed_apps` (and `X-PocketPilot-Capabilities` header):

```json
{
  "version": 1,
  "session": "e769d254-d466-4159-a5a1-398cb5caf405",
  "id": "22524810-2e68-481b-b1c9-130ca3da461e",
  "phase": "plan",
  "mode": "DO",
  "goal": "Enter the number seven using the keypad",
  "package": "com.sec.android.app.popupcalculator",
  "local_change": false,
  "capabilities": ["open_app", "click", "type", "scroll", "swipe", "back", "verify", "complete", "stop"],
  "controls": [
    {"id": 7, "label": "7", "click": true, "edit": false, "selected": false, "scroll": false, "box": [40,550,240,640], "region": "M"}
  ],
  "ocr": [{"text": "7", "box": [130,582,152,608]}],
  "jpeg": "<base64-jpeg>"
}
```

## Response Contract

Echo the exact `id` and `version: 1`. Duplicate request IDs return HTTP `409`. Combined `verify + plan` allows returning `verified: true`, `done: false`, and the next grounded `step` in one round-trip.

```json
{"version":1,"id":"22524810-2e68-481b-b1c9-130ca3da461e","done":false,"summary":"Tap 7","step":{"type":"click","node_id":7}}
```

Final verified completion:

```json
{"version":1,"id":"f9a23b18-741d-48bf-a8c1-c809de324270","verified":true,"done":true,"summary":"Entered 7"}
```

## Accepted step objects

| Type | Fields | Capability / Constraint |
| --- | --- | --- |
| `click` | `node_id` | Core v1 · Integer ID of a clickable control |
| `point` | `x`, `y` | Core v1 · Integers `0..1000` mapped to one unique clickable control `< 1/3` screen area |
| `type` | `node_id`, `text` | Core v1 · Editable control, nonblank non-sensitive text up to 120 chars |
| `scroll` | `direction` | Core v1 · `up`, `down`, `left`, or `right` |
| `swipe` | `direction` | 4.0 extension (auto-downgrades to `scroll` for 3.0 clients) |
| `focus` | `node_id` | 4.0 extension (auto-downgrades to `click` if unsupported) |
| `system` | `action` | Core v1 · `back` only |
| `open` | `app` | Core v1 · Exact unique installed app label |

See [`docs/SECURITY.md`](docs/SECURITY.md), [`docs/VISUAL_AGENT.md`](docs/VISUAL_AGENT.md), and [`backend/README.md`](backend/README.md) for full details.
