# PocketPilot 4.0 Visual Intelligence Engine

The Visual Intelligence Engine enables PocketPilot to understand and operate unfamiliar Android apps without requiring developers to hardcode per-app commands.

## Unified Three-Layer Screen Representation

For every `/step` request, `buildUnifiedScreen()` (`/backend/src/protocol.ts`) combines three perception channels into a single grounded screen model:

1. **Accessibility Intelligence**
   - Node IDs, display labels, resource IDs, clickable/editable/selected/scrollable flags.
   - Normalized bounding boxes (`[left, top, right, bottom]` in `0..1000` screen coordinates).
   - Screen regions (`T` top header, `M` middle content, `B` bottom navigation) and active package name.

2. **OCR Intelligence**
   - ML Kit OCR lines with normalized bounding boxes (supports English, Devanagari/Hindi, and Hinglish text).
   - Spatial text-to-control fusion: every OCR bounding box whose center falls inside a clickable/editable control is attached to that control as `ocrText`, enriching unlabeled icons and custom-drawn views (such as calculator keypads or WebViews).
   - Remaining unmatched OCR lines are preserved with region tags (`T`/`M`/`B`) for visual context and outcome verification.

3. **Visual Intelligence**
   - Scaled JPEG screenshot verified by magic bytes (`FF D8 FF`) and byte size bounds.
   - Passed to multimodal vision providers only when needed (ambiguous/unlabeled controls, visual verification, or recovery after failed actions) and only when allowed by privacy policy (`ALLOW_EXTERNAL_SCREENSHOT_PROVIDER` for external providers; unrestricted for local self-hosted models).

## Grounded Action Space & Capability Negotiation

Every action returned by the backend is validated by `validateAndGroundStep()` before leaving the server:

- **Core v1 actions** (always supported): `click(node_id)`, `type(node_id, text)`, `point(x, y)`, `scroll(up|down|left|right)`, `system(back)`, `open(app)`.
- **Extended 4.0 actions** (advertised via `capabilities` body field or `X-PocketPilot-Capabilities` header): `swipe(direction)`, `focus(node_id)`, `wait(ms)`.
- **Graceful downgrade**: If a model emits `swipe` or `focus` for an older PocketPilot 3.0 client that does not advertise those capabilities, the backend downgrades `swipe → scroll` and `focus → click` automatically.
- **Strict point grounding**: `point(x, y)` is accepted only if `(x, y)` uniquely intersects **exactly one** clickable control whose area is smaller than 1/3 of the screen (`resolveUniquePointControl`). Oversized containers or overlapping ambiguous boxes are rejected fail-closed.

## Combined Verify + Plan & Recovery

To cut round-trips in half on multi-step tasks:

- After executing step $N$, Android sends a single `phase: "verify"` request carrying `previous` (what was attempted), `local_change` (whether Accessibility/OCR observed a delta), and the updated screen snapshot.
- The backend verifies step $N$ **and** returns step $N+1$ (or `done: true`) in the **same HTTP response**.
- **Loop prevention**: `SessionStore.detectLoop()` tracks `(screenDigest, actionKey)` pairs across the session. Repeating the same action on the same unchanged screen or failing twice in a row escalates to Tier-2 recovery or stops cleanly with a factual explanation.
- **Generalizable keypad reasoning**: Both Android (`SkydivePlanner.planLocalKeypad`) and Backend Tier-0 (`LocalDeterministicProvider`) detect calculator/PIN-free numeric keypads structurally (clickable `0-9`, `+`, `-`, `×`, `÷`, `=` buttons + top formula display) and step through multi-digit expressions cleanly without hardcoding a single calculator package.
