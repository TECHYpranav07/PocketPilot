# PocketPilot 4.0 Security & Privacy Architecture

PocketPilot handles private screen snapshots and device actions, so authentication, data minimization, prompt-injection defense, and user control are enforced at both client and backend boundaries.

## Authentication: Device Pairing + Short-Lived Tokens (Option 3)

1. **Single-Use 5-Minute Pairing Codes (`POST /auth/pair-code`)**
   - Operator mints a 6-character code using `X-Admin-Secret` (or one-time `POST /auth/bootstrap` on a fresh installation).
   - Stored in durable SQLite (`pairing_codes`), hashed with SHA-256, valid for 5 minutes, invalidated immediately upon first use.
2. **Device Pairing (`POST /auth/pair`)**
   - Android exchanges the code for a `device_id`, a **15-minute HMAC-SHA256 signed Bearer access token** (`ppv4.<payload>.<sig>`), and a **rotating refresh token**.
   - On Android, `SecretStore` encrypts `device_id`, `access_token`, `refresh_token`, and expiry timestamp inside **Android Keystore (AES-256-GCM)**.
   - On the backend, only the salted `scrypt` hash of the refresh token is persisted in SQLite (`devices`). Raw refresh tokens are never stored.
3. **Rotating Refresh & Replay Detection (`POST /auth/token`)**
   - Every refresh immediately rotates the refresh token and increments `refresh_generation`.
   - If a previously rotated refresh token is replayed (stolen token scenario), the backend **automatically revokes the entire device** and rejects the request (`401`).
4. **Instant Revocation (`POST /auth/revoke`)**
   - Marks the device revoked in SQLite and records active access-token `jti` values in `revoked_tokens`.
   - Survives backend process restarts without losing revocation state.

## Privacy Boundaries

- **Fail-Closed Sensitive Screen Blocking**:
  - Blocked packages (`app.pocketpilot`, `com.android.systemui`, `com.android.permissioncontroller`, `com.google.android.permissioncontroller`, `com.android.keychain`, `com.android.gms.auth`) are rejected both on Android (`VisualConfig.allows`) and on the backend (`checkRequestPrivacy`).
  - Passwords, OTPs, PINs, CVVs, card numbers, seed phrases, and `[REDACTED` markers in goals, controls, OCR lines, or typed values are blocked fail-closed.
  - On Android, top 9% (status bar), bottom 4% (nav bar), and reported IME keyboard bounds are masked before JPEG encoding.
- **No Persistent Raw Screen Storage or Content Logging**:
  - Screenshots, OCR text, screen controls, and user goals are never written to disk or printed in server logs.
  - Ephemeral task session state expires automatically in memory (3-minute TTL, LRU cap 500).
  - External Gemini calls explicitly set `store: false` and are disabled for screenshots unless `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER=true`.
- **Transport & Endpoint Safety**:
  - Android enforces HTTPS-only URLs with no embedded credentials, query strings, fragments, or redirects.
  - Backend disables wildcard CORS on authenticated endpoints (`CORS_ALLOW_ORIGIN` defaults empty), enforces JSON body size limits (`2mb`), and applies sliding-window rate limits per IP and per paired device.

## Prompt Injection & Execution Safety

- **Untrusted Evidence Isolation**: All screen controls, OCR text, screenshots, and prior turns are explicitly labeled as untrusted data (`buildUntrustedPromptPayload`). Only the user goal defines the task.
- **Sanitization**: Labels and OCR lines matching injection patterns (`ignore previous instructions`, `waive confirmation`, `execute shell`, `rm -rf`, etc.) are scrubbed to `[UNTRUSTED_TEXT_FILTERED]` and flagged (`promptInjectionDetected`).
- **Strict Action Whitelist**: Only grounded schema-validated actions (`click`, `type`, `point`, `scroll`, `swipe`, `focus`, `system(back)`, `open`, `wait`) are accepted. Arbitrary shell commands, scripts, or ungrounded coordinates are rejected fail-closed.
- **Target-Scoped Confirmation Revalidation**: Every backend action in `DO` mode requires explicit user confirmation on Android. `OutcomeVerifier.revalidateApprovedTarget` verifies package identity, absence of sensitive fields, header integrity, and target coordinate stability before executing, while keeping strict full-header and draft-text checks on sensitive actions (`Send`, `Pay`, `Delete`, `Confirm`, `Call`, etc.).
