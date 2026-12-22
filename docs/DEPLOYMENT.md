# PocketPilot 4.1 deployment

## Local checks

Use Node.js 24 and run these commands in the backend directory.

~~~sh
npm ci
npm run build
npm test
npm run start:local
~~~

Visit http://127.0.0.1:3000/health on the same computer. Expect status ok, mode local and SQLite ready. Local mode uses rules without a paid service. Unrecognized tasks return an unsuccessful result. There is no visual model in this mode.

## Phone setup

1. Set NODE_ENV to production and supply PAIRING_ADMIN_SECRET and TOKEN_SIGNING_SECRET as separate private environment variables. Keep AUTH_DB_PATH on a persistent writable volume. Do not commit secrets.
2. Set REASONING_PROVIDER to local for rules or ollama for local inference. For Ollama set LOCAL_LLM_BASE_URL to the trusted local origin, LOCAL_FAST_MODEL and LOCAL_VISION_MODEL to installed compatible model names. Keep ALLOW_EXTERNAL_SCREENSHOT_PROVIDER false.
3. Run npm start from backend. The default host is loopback. Use a trusted HTTPS reverse proxy with a certificate the phone trusts. Restrict direct backend access and have the proxy overwrite forwarding headers. Keep administrative routes private. Production bootstrap is disabled.
4. Follow the [pairing guide](../backend/README.md) using the protected HTTPS origin for production requests. Enter the full HTTPS /step URL in Android. Allow only the test packages. Start with synthetic content and Show mode.
5. Test Stop, approval, revocation and blocked requests before enabling Do. Keep the PC awake during testing. Measure cold starts and inference on the actual hardware.

## Container option

From backend, run docker build -t pocketpilot-backend:4.1 . and mount a persistent volume at /app/data writable by the node user. Pass the same production environment variables to the container. Publish port 3000 only to the trusted proxy.

No hosting subscription or paid API is required for local checks. No third-party hosting price or latency is guaranteed.
