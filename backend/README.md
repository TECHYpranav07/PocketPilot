# PocketPilot 4.0 Visual Intelligence Backend

A zero-budget (₹0), provider-independent, TypeScript/Node.js backend implementing the PocketPilot Visual Agent protocol (`VISUAL_BACKEND.md` v1 + 4.0 capability negotiation), durable SQLite device-pairing authentication, unified Accessibility + OCR + Visual screen fusion, and privacy-first fail-closed safety controls.

## Requirements

- **Node.js 22+** (uses built-in `node:sqlite` for durable pairing storage with zero native compilation dependencies)
- Optional local AI inference: **Ollama** (`qwen2.5:3b`, `qwen2.5vl:7b`), llama.cpp, vLLM, or any OpenAI-compatible server
- Optional external AI provider: `GEMINI_API_KEY` (server-side only; disabled for screenshots unless `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER=true`)

## Quick Start (Local Development — ₹0)

From the repository root:

```bash
npm install
cp backend/.env.example backend/.env
npm run dev
```

The server listens on `http://0.0.0.0:3000` (configurable via `PORT`).

Verify health:

```bash
curl -s http://127.0.0.1:3000/health
```

Run automated tests, typecheck, and build:

```bash
npm run lint
npm test
npm run build
```

## Environment Variables

See `backend/.env.example` for the full list. Key variables:

| Variable | Default | Description |
| --- | --- | --- |
| `PORT` | `3000` | HTTP listen port |
| `AUTH_DB_PATH` | `./backend/data/auth.sqlite` | Durable SQLite path for paired devices, hashed refresh tokens, and revocations |
| `AUTH_SIGNING_SECRET` | Auto-generated in dev; **required in production** | HMAC-SHA256 signing key for 15-minute access tokens |
| `ADMIN_BOOTSTRAP_SECRET` | _(empty)_ | Operator secret required to mint 5-minute single-use pairing codes (`X-Admin-Secret`) |
| `PRIMARY_PROVIDER` | `local` | `local`, `openai_compat`, `gemini`, or `mock` |
| `OPENAI_COMPAT_BASE_URL` | `http://127.0.0.1:11434/v1` | Local Ollama / llama.cpp / vLLM / LM Studio endpoint |
| `OPENAI_COMPAT_FAST_MODEL` | `qwen2.5:3b` | Fast text/structured reasoning model |
| `OPENAI_COMPAT_VISION_MODEL` | `qwen2.5vl:7b` | Local multimodal vision model |
| `GEMINI_API_KEY` | _(optional)_ | Server-side Gemini API key (optional) |
| `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER` | `false` | Explicit opt-in gate before sending screenshots to external APIs |

## Device Pairing Walkthrough (Option 3 Auth)

1. **Generate a 5-minute single-use pairing code** (as backend operator):
   ```bash
   curl -s -X POST http://127.0.0.1:3000/auth/pair-code \
     -H "X-Admin-Secret: $ADMIN_BOOTSTRAP_SECRET" \
     -H "Content-Type: application/json" \
     -d '{"label":"Galaxy M52"}'
   ```
   Or, on a brand-new server with no `ADMIN_BOOTSTRAP_SECRET`, call `POST /auth/bootstrap` once to mint the initial admin secret.

2. **Pair the Android device** (in PocketPilot Settings → *Visual backend · 4.0* → enter endpoint + 6-character pairing code → tap **Pair Device**):
   ```bash
   curl -s -X POST http://127.0.0.1:3000/auth/pair \
     -H "Content-Type: application/json" \
     -d '{"code":"A2B3C4","device_name":"Galaxy M52"}'
   ```
   Returns `device_id`, 15-minute `access_token`, and rotating `refresh_token` (stored in Android Keystore AES-256-GCM).

3. **Refresh before expiry** (`POST /auth/token`):
   Rotates the refresh token immediately. Replaying a previously rotated refresh token automatically revokes the entire device session.

4. **Revoke a device** (`POST /auth/revoke`):
   Instantly invalidates both the device's refresh credentials and active access token IDs (`jti`), persisted in SQLite across server restarts.

## Running with Local Ollama (Zero-Budget Multimodal)

```bash
ollama pull qwen2.5:3b
ollama pull qwen2.5vl:7b
PRIMARY_PROVIDER=openai_compat \
OPENAI_COMPAT_BASE_URL=http://127.0.0.1:11434/v1 \
OPENAI_COMPAT_FAST_MODEL=qwen2.5:3b \
OPENAI_COMPAT_VISION_MODEL=qwen2.5vl:7b \
npm run dev
```

## Docker

```bash
docker build -f backend/Dockerfile -t pocketpilot-backend:4.0 .
docker run -p 3000:3000 \
  -e NODE_ENV=production \
  -e AUTH_SIGNING_SECRET="$(openssl rand -hex 32)" \
  -e ADMIN_BOOTSTRAP_SECRET="$(openssl rand -hex 24)" \
  -v pocketpilot_auth:/data \
  -e AUTH_DB_PATH=/data/auth.sqlite \
  pocketpilot-backend:4.0
```
