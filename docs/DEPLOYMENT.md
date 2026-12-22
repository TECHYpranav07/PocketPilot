# PocketPilot 4.0 Zero-Budget Deployment Guide

PocketPilot 4.0 is engineered to operate at **₹0** with zero mandatory credit card registration, no paid database dependency, and no reliance on expiring promotional credits.

## Verified Zero-Budget Hosting Comparison

> Always verify current provider terms before deploying. Hosting free-tier limits can change over time.

| Option | Monthly Cost | Credit Card Required? | Cold Starts | Suitable for Local Vision Models (Ollama)? | Notes & Real Limits |
| --- | --- | --- | --- | --- | --- |
| **1. Self-Hosted PC / Laptop + Cloudflare Tunnel** *(Recommended)* | **₹0** (permanent) | **No** | **None (0 ms)** | **Yes** (runs Ollama locally) | Best latency, full privacy (screenshots never leave your machine), persistent SQLite on local disk, free HTTPS `trycloudflare.com` or custom-domain tunnel. Requires your PC to be awake while testing. |
| **2. Render Free Web Service** | ₹0 (limited free tier) | No | **Yes (30–60 s)** after 15 min idle | No (512 MB RAM cap) | 750 free instance hours/month, limited bandwidth, ephemeral filesystem (paired SQLite resets on redeploy/spin-down unless external volume is attached). Best for lightweight testing with optional external API. |
| **3. Koyeb Free Tier** | ₹0 (limited free tier) | Usually No *(anti-fraud may ask on some accounts)* | Yes (scale-to-zero) | No (512 MB RAM cap) | Single small web service instance; ephemeral local disk; scale-to-zero introduces wake latency. |
| **4. Railway** | Trial / limited free credit | No for initial trial | Low | No | Limited trial credit (then small monthly credit cap; service pauses once exhausted). Not a guaranteed permanent unlimited free host. |
| **5. Fly.io** | Free allowance | **Yes (card required)** | Configurable | Limited | Requires credit card on file for ongoing free allowance — **not recommended** for strict no-card zero-budget setups. |

## Recommended Option 1: Local Machine + Ollama + Cloudflare Tunnel (₹0, Full Privacy)

### Step 1 — Install local open-source models (optional, for offline multimodal reasoning)

Recommended models based on hardware:

- **8 GB RAM / CPU or modest GPU**: `qwen2.5:3b` (fast structured JSON reasoning, Apache 2.0) + `moondream` or `qwen2.5vl:3b` (lightweight vision).
- **16 GB+ RAM / 8 GB+ VRAM**: `qwen2.5:3b` (Tier-1 fast) + `qwen2.5vl:7b` (Tier-2 multimodal vision, strong UI/OCR layout understanding).

```bash
ollama pull qwen2.5:3b
ollama pull qwen2.5vl:7b
```

### Step 2 — Configure and start the backend

```bash
cp backend/.env.example backend/.env
```

Edit `backend/.env`:

```env
PORT=3000
NODE_ENV=production
AUTH_DB_PATH=./backend/data/auth.sqlite
AUTH_SIGNING_SECRET=<output of: openssl rand -hex 32>
ADMIN_BOOTSTRAP_SECRET=<output of: openssl rand -hex 24>
PRIMARY_PROVIDER=openai_compat
OPENAI_COMPAT_BASE_URL=http://127.0.0.1:11434/v1
OPENAI_COMPAT_FAST_MODEL=qwen2.5:3b
OPENAI_COMPAT_VISION_MODEL=qwen2.5vl:7b
ALLOW_EXTERNAL_SCREENSHOT_PROVIDER=false
```

Start the server:

```bash
npm run build
npm start
```

### Step 3 — Expose HTTPS safely to your Android phone (₹0)

Install `cloudflared` and run:

```bash
cloudflared tunnel --url http://127.0.0.1:3000
```

Cloudflare prints an `https://<random>.trycloudflare.com` URL. Enter `https://<random>.trycloudflare.com/step` in PocketPilot Android Settings → *Visual backend · 4.0*, mint a 5-minute pairing code from your local terminal, and tap **Pair Device**.

### Step 4 — Optional: Docker deployment

```bash
docker build -f backend/Dockerfile -t pocketpilot-backend:4.0 .
docker run -d --name pocketpilot-backend \
  --restart unless-stopped \
  -p 3000:3000 \
  --env-file backend/.env \
  -v pocketpilot_data:/data \
  -e AUTH_DB_PATH=/data/auth.sqlite \
  pocketpilot-backend:4.0
```

## Optional External Free-Tier Provider (Gemini)

If your computer cannot run local vision models and you choose to use Google AI Studio's free tier (where eligible and subject to Google's terms):

```env
PRIMARY_PROVIDER=gemini
GEMINI_API_KEY=<server-side key only>
GEMINI_FAST_MODEL=gemini-3.5-flash-lite
GEMINI_VISION_MODEL=gemini-helium
ALLOW_EXTERNAL_SCREENSHOT_PROVIDER=true
```

Never place `GEMINI_API_KEY` in the Android client or commit `.env` to Git. Keep `ALLOW_EXTERNAL_SCREENSHOT_PROVIDER=false` unless you explicitly accept sending non-sensitive screenshots to that external provider.
