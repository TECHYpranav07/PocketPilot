import express, { type NextFunction, type Request, type Response } from "express";
import { z } from "zod";
import { AuthStore, type VerifiedAccessToken } from "./authStore.js";
import type { BackendConfig } from "./config.js";
import { MetricsTracker } from "./metrics.js";
import { computeScreenDigest, hashOpaque, validateJpegBase64 } from "./privacy.js";
import {
  buildUnifiedScreen,
  checkRequestPrivacy,
  EXTENDED_CAPABILITIES,
  extractCapabilities,
  MAX_RESPONSE_BYTES,
  StepRequestSchema,
} from "./protocol.js";
import { ProviderRouter } from "./providers/router.js";
import type { ReasoningProvider } from "./providers/types.js";
import { SlidingWindowRateLimiter } from "./rateLimit.js";
import { EphemeralSessionStore } from "./sessionStore.js";

export interface AppDependencies {
  config: BackendConfig;
  authStore?: AuthStore;
  sessionStore?: EphemeralSessionStore;
  metrics?: MetricsTracker;
  customProvider?: ReasoningProvider;
}

export interface CreatedBackend {
  app: express.Express;
  authStore: AuthStore;
  sessionStore: EphemeralSessionStore;
  metrics: MetricsTracker;
  router: ProviderRouter;
  close: () => void;
}

interface AuthenticatedRequest extends Request {
  auth?: VerifiedAccessToken;
}

const BootstrapSchema = z.object({
  admin_secret: z.string().min(12).max(128),
});

const PairCodeReqSchema = z.object({
  device_label: z.string().trim().min(1).max(64).optional(),
});

const PairExchangeSchema = z.object({
  pairing_code: z.string().trim().min(6).max(32),
  device_name: z.string().trim().min(1).max(64).optional(),
});

const TokenRefreshSchema = z.object({
  device_id: z.string().trim().min(8).max(64),
  refresh_token: z.string().trim().min(16).max(256),
});

const RevokeSchema = z.object({
  device_id: z.string().trim().min(8).max(64).optional(),
});

function extractBearerToken(req: Request): string | null {
  const header = req.header("authorization") ?? "";
  const match = header.match(/^Bearer\s+([^\s]+)$/i);
  return match?.[1] ?? null;
}

function getClientIp(req: Request): string {
  return req.ip || req.socket.remoteAddress || "unknown";
}

export function createBackendApp(deps: AppDependencies): CreatedBackend {
  const bootStart = performance.now();
  const { config } = deps;

  const authStore =
    deps.authStore ??
    new AuthStore(
      config.authDbPath,
      config.tokenSigningSecret,
      config.pairingCodeTtlSeconds,
      config.accessTokenTtlSeconds,
    );

  const sessionStore =
    deps.sessionStore ?? new EphemeralSessionStore(config.sessionTtlMs, config.maxActiveSessions);

  const metrics = deps.metrics ?? new MetricsTracker();
  const router = new ProviderRouter(config, deps.customProvider);
  const stepLimiter = new SlidingWindowRateLimiter(config.rateLimitWindowMs, config.rateLimitMaxRequests);
  const authLimiter = new SlidingWindowRateLimiter(60_000, 20);

  const app = express();
  app.disable("x-powered-by");
  app.set("trust proxy", 1);

  // Strict security headers & zero-cache policy
  app.use((req, res, next) => {
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("Pragma", "no-cache");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Referrer-Policy", "no-referrer");

    // Explicit origin allowlist only (never wildcard '*' on authenticated endpoints)
    const origin = req.header("origin");
    if (origin && config.allowedOrigins.includes(origin)) {
      res.setHeader("Access-Control-Allow-Origin", origin);
      res.setHeader("Vary", "Origin");
      res.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Admin-Secret, X-PocketPilot-Capabilities");
      res.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
    }

    if (req.method === "OPTIONS") {
      res.status(204).end();
      return;
    }

    // Enforce HTTPS in production behind reverse proxy (except health probes)
    if (
      config.requireHttpsHeader &&
      req.path !== "/health" &&
      req.path !== "/" &&
      req.protocol !== "https" &&
      req.header("x-forwarded-proto") !== "https"
    ) {
      res.status(403).json({ error: "HTTPS is required" });
      return;
    }
    next();
  });

  // Strict JSON size cap (~2.1 MB covers 1.5MB base64 JPEG + controls/OCR JSON)
  app.use(express.json({ limit: "2200kb" }));

  // Handle malformed JSON cleanly without leaking stack traces or request payloads
  app.use((err: unknown, _req: Request, res: Response, next: NextFunction) => {
    if (err instanceof SyntaxError && "status" in err) {
      res.status(400).json({ error: "Malformed JSON request body" });
      return;
    }
    if (typeof err === "object" && err !== null && "type" in err && (err as { type?: string }).type === "entity.too.large") {
      res.status(413).json({ error: "Request payload exceeds maximum size limit" });
      return;
    }
    next(err);
  });

  function requireDeviceAuth(req: AuthenticatedRequest, res: Response, next: NextFunction): void {
    const token = extractBearerToken(req);
    if (!token) {
      res.status(401).json({ error: "Missing Bearer session token" });
      return;
    }
    const verified = authStore.verifyAccessToken(token);
    if (!verified) {
      res.status(401).json({ error: "Invalid, expired, or revoked session token" });
      return;
    }
    req.auth = verified;
    next();
  }

  function requireAdminAuth(req: Request, res: Response, next: NextFunction): void {
    const candidate = req.header("x-admin-secret") ?? extractBearerToken(req) ?? "";
    if (!authStore.verifyAdminSecret(candidate, config.pairingAdminSecret)) {
      res.status(401).json({ error: "Invalid admin authorization" });
      return;
    }
    next();
  }

  // Non-sensitive service status overview (serves port 3000 cleanly for AI Studio / container probes)
  app.get("/", (_req, res) => {
    const providerStatus = router.describeStatus();
    const adminConfigured = config.pairingAdminSecret.length > 0 || authStore.hasClaimedAdminSecret();
    res.status(200).json({
      service: "PocketPilot 4.1 Visual Intelligence Backend",
      protocol_version: 1,
      capabilities: EXTENDED_CAPABILITIES,
      status: authStore.isHealthy() ? "ok" : "degraded",
      auth: {
        mode: "device-pairing-short-lived-session-tokens",
        admin_configured: adminConfigured,
        access_token_ttl_seconds: config.accessTokenTtlSeconds,
        pairing_code_ttl_seconds: config.pairingCodeTtlSeconds,
      },
      reasoning: providerStatus,
      endpoints: {
        health: "GET /health",
        metrics: "GET /metrics (Bearer)",
        pair_code: "POST /auth/pair-code (Admin)",
        pair: "POST /auth/pair",
        token_refresh: "POST /auth/token",
        revoke: "POST /auth/revoke (Bearer or Admin)",
        visual_step: "POST /step (Bearer)",
      },
    });
  });

  app.get("/health", (_req, res) => {
    const dbOk = authStore.isHealthy();
    res.status(dbOk ? 200 : 503).json({
      status: dbOk ? "ok" : "unhealthy",
      version: "4.1.0",
      protocol_version: 1,
      auth_store: dbOk ? "sqlite-ready" : "error",
      active_sessions: sessionStore.activeSessionCount(),
      reasoning: router.describeStatus(),
    });
  });

  app.get("/metrics", requireDeviceAuth, (_req, res) => {
    res.status(200).json(metrics.report());
  });

  // One-time bootstrap ONLY when PAIRING_ADMIN_SECRET env var is unset and not yet claimed
  app.post("/auth/bootstrap", (req, res) => {
    if (config.nodeEnv === "production") {
      res.status(403).json({ error: "Configure the admin secret before deployment" });
      return;
    }
    const ipLimit = authLimiter.check(`bootstrap:${getClientIp(req)}`);
    if (!ipLimit.allowed) {
      res.setHeader("Retry-After", String(ipLimit.retryAfterSeconds));
      res.status(429).json({ error: "Rate limit exceeded" });
      return;
    }
    if (config.pairingAdminSecret.length > 0 || authStore.hasClaimedAdminSecret()) {
      res.status(409).json({ error: "Admin secret is already configured" });
      return;
    }
    const parsed = BootstrapSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: "Admin secret must be at least 12 characters" });
      return;
    }
    const claimed = authStore.claimInitialAdminSecret(parsed.data.admin_secret);
    if (!claimed) {
      res.status(409).json({ error: "Admin secret is already configured" });
      return;
    }
    res.status(201).json({ status: "admin_secret_claimed" });
  });

  // Admin mints a single-use 5-minute pairing code
  app.post("/auth/pair-code", requireAdminAuth, (req, res) => {
    const parsed = PairCodeReqSchema.safeParse(req.body ?? {});
    if (!parsed.success) {
      res.status(400).json({ error: "Invalid pairing code request" });
      return;
    }
    const issued = authStore.createPairingCode(parsed.data.device_label);
    res.status(201).json({
      pairing_code: issued.code,
      expires_in: issued.ttlSeconds,
      expires_at: issued.expiresAt,
    });
  });

  // Android device exchanges single-use pairing code for device_id + rotating refresh token + 15m access token
  app.post("/auth/pair", (req, res) => {
    const ipLimit = authLimiter.check(`pair:${getClientIp(req)}`);
    if (!ipLimit.allowed) {
      res.setHeader("Retry-After", String(ipLimit.retryAfterSeconds));
      res.status(429).json({ error: "Too many pairing attempts" });
      return;
    }
    const parsed = PairExchangeSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: "Invalid pairing payload" });
      return;
    }
    const tokens = authStore.pairDevice(parsed.data.pairing_code, parsed.data.device_name);
    if (!tokens) {
      res.status(401).json({ error: "Invalid, expired, or already-used pairing code" });
      return;
    }
    res.status(200).json({
      device_id: tokens.deviceId,
      access_token: tokens.accessToken,
      token_type: "Bearer",
      expires_in: tokens.accessTokenExpiresIn,
      refresh_token: tokens.refreshToken,
      refresh_generation: tokens.refreshGeneration,
    });
  });

  // Exchanges rotating refresh token for a fresh 15-minute access token + next refresh token
  app.post("/auth/token", (req, res) => {
    const ipLimit = authLimiter.check(`token:${getClientIp(req)}`);
    if (!ipLimit.allowed) {
      res.setHeader("Retry-After", String(ipLimit.retryAfterSeconds));
      res.status(429).json({ error: "Too many token refresh attempts" });
      return;
    }
    const parsed = TokenRefreshSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: "Invalid token refresh payload" });
      return;
    }
    const rotated = authStore.rotateRefreshToken(parsed.data.device_id, parsed.data.refresh_token);
    if (!rotated) {
      res.status(401).json({ error: "Invalid or revoked refresh credentials" });
      return;
    }
    res.status(200).json({
      device_id: rotated.deviceId,
      access_token: rotated.accessToken,
      token_type: "Bearer",
      expires_in: rotated.accessTokenExpiresIn,
      refresh_token: rotated.refreshToken,
      refresh_generation: rotated.refreshGeneration,
    });
  });

  // Revoke device immediately (callable by the paired device itself via Bearer token, or by admin)
  app.post("/auth/revoke", (req: AuthenticatedRequest, res) => {
    const parsed = RevokeSchema.safeParse(req.body ?? {});
    if (!parsed.success) {
      res.status(400).json({ error: "Invalid revoke payload" });
      return;
    }

    const adminHeader = req.header("x-admin-secret") ?? "";
    const isAdmin = adminHeader.length > 0 && authStore.verifyAdminSecret(adminHeader, config.pairingAdminSecret);

    if (isAdmin && parsed.data.device_id) {
      const revoked = authStore.revokeDevice(parsed.data.device_id);
      sessionStore.clearDeviceSessions(parsed.data.device_id);
      res.status(200).json({ revoked, device_id: parsed.data.device_id });
      return;
    }

    const bearer = extractBearerToken(req);
    const verified = bearer ? authStore.verifyAccessToken(bearer) : null;
    if (!verified) {
      res.status(401).json({ error: "Valid session token or admin secret required" });
      return;
    }
    const targetDevice = parsed.data.device_id ?? verified.deviceId;
    if (targetDevice !== verified.deviceId) {
      res.status(403).json({ error: "Devices can only revoke their own credentials" });
      return;
    }
    authStore.revokeAccessToken(verified.jti, verified.exp * 1000);
    const revoked = authStore.revokeDevice(verified.deviceId);
    sessionStore.clearDeviceSessions(verified.deviceId);
    res.status(200).json({ revoked, device_id: verified.deviceId });
  });

  app.get("/auth/devices", requireAdminAuth, (_req, res) => {
    res.status(200).json({ devices: authStore.listDevices() });
  });

  // Main PocketPilot 3.0 / 4.0 Visual Reasoning Endpoint
  app.post("/step", requireDeviceAuth, async (req: AuthenticatedRequest, res: Response) => {
    const reqStart = performance.now();
    const deviceId = req.auth!.deviceId;

    const rate = stepLimiter.check(`step:${deviceId}`);
    if (!rate.allowed) {
      res.setHeader("Retry-After", String(rate.retryAfterSeconds));
      metrics.recordOutcome(false);
      res.status(429).json({ error: "Rate limit exceeded" });
      return;
    }

    const parsed = StepRequestSchema.safeParse(req.body);
    if (!parsed.success) {
      metrics.recordOutcome(false);
      res.status(400).json({
        error: "Request failed protocol validation",
        issues: parsed.error.issues.slice(0, 5).map((i) => ({ path: i.path.join("."), message: i.message })),
      });
      return;
    }

    const stepReq = parsed.data;

    // Replay protection: every POST must carry a unique id
    if (!sessionStore.claimRequestId(deviceId, stepReq.id)) {
      metrics.recordOutcome(false);
      res.status(409).json({ error: "Duplicate request id rejected" });
      return;
    }

    // Validate JPEG payload when attached
    let jpegHash = "no-image";
    if (stepReq.jpeg) {
      const jpegCheck = validateJpegBase64(stepReq.jpeg);
      if (!jpegCheck.valid) {
        metrics.recordOutcome(false);
        res.status(400).json({ error: jpegCheck.reason ?? "Invalid JPEG image" });
        return;
      }
      jpegHash = hashOpaque(stepReq.jpeg).slice(0, 24);
    }

    // Privacy check: fail closed on protected apps, passwords, OTP, card numbers
    const privacy = checkRequestPrivacy(stepReq);
    if (!privacy.allowed) {
      metrics.recordOutcome(false);
      res.status(200).json({
        version: 1,
        id: stepReq.id,
        done: true, succeeded: false,
        ...(stepReq.phase === "verify" ? { verified: false } : {}),
        summary: privacy.reason ?? "Sensitive screen blocked",
      });
      return;
    }

    const screenDigest = computeScreenDigest({
      packageName: stepReq.package,
      controls: stepReq.controls,
      ocr: stepReq.ocr,
      jpegHash,
    });

    const session = sessionStore.getOrCreate(deviceId, stepReq.session, stepReq.goal, stepReq.package, screenDigest);
    const capabilities = extractCapabilities(stepReq, req.header("x-pocketpilot-capabilities") ?? undefined);
    const unified = buildUnifiedScreen(stepReq);

    // Safe short-lived cache for identical unchanged planning requests (never caches verify turns)
    const cacheKey = `${deviceId}::${stepReq.mode}::${hashOpaque(JSON.stringify([stepReq.session, stepReq.goal, stepReq.context_turns, stepReq.allowed_apps, [...capabilities].sort()]))}::${screenDigest}`;
    if (stepReq.phase === "plan") {
      const cached = sessionStore.getCachedPlan(cacheKey);
      if (cached) {
        const totalMs = Math.round(performance.now() - reqStart);
        metrics.record("backend_total_ms", totalMs);
        metrics.recordOutcome(true, true);
        res.status(200).json({
          ...cached,
          id: stepReq.id,
          meta: cached.meta ? { ...cached.meta, cache_hit: true } : undefined,
        });
        return;
      }
    }

    // Cancellation support when client drops connection
    const abortController = new AbortController();
    const onAborted = () => abortController.abort();
    req.on("aborted", onAborted);
    res.on("close", () => {
      if (!res.writableEnded) abortController.abort();
    });

    try {
      const result = await router.decide(
        stepReq,
        unified,
        session,
        capabilities,
        screenDigest,
        (proposedStep) => sessionStore.isLoopAction(session, screenDigest, proposedStep),
        abortController.signal,
      );

      // Update ephemeral session memory (digests & short summaries only, never raw images)
      if (result.response.meta?.recovery) {
        session.recoveryAttempts += 1;
      }
      sessionStore.recordDecision(
        session,
        {
          phase: stepReq.phase,
          summary: result.response.step ? JSON.stringify(result.response.step) : (result.response.summary ?? "done"),
          stepType: result.response.step?.type,
          verified: result.response.verified,
          packageName: stepReq.package,
          screenDigest,
        },
        result.response.step ?? null,
      );

      // Enforce 16,384 character wire limit from VISUAL_BACKEND.md
      let payload: typeof result.response = { ...result.response, succeeded: result.succeeded };
      let serialized = JSON.stringify(payload);
      if (Buffer.byteLength(serialized, "utf8") > MAX_RESPONSE_BYTES) {
        payload = {
          version: 1,
          id: stepReq.id,
          done: true, succeeded: false,
          ...(stepReq.phase === "verify" ? { verified: false } : {}),
          summary: (payload.summary ?? "Response truncated").slice(0, 120),
        };
        serialized = JSON.stringify(payload);
      }

      if (stepReq.phase === "plan" && result.succeeded && !payload.done) {
        const { id: _ignored, ...cacheable } = payload;
        sessionStore.setCachedPlan(cacheKey, cacheable);
      }

      const totalMs = Math.round(performance.now() - reqStart);
      metrics.record("model_inference_ms", result.inferenceMs);
      metrics.record("backend_total_ms", totalMs);
      metrics.recordOutcome(payload.succeeded === true);

      res.status(200).type("application/json").send(serialized);
    } catch (err) {
      metrics.recordOutcome(false);
      if (abortController.signal.aborted || (err instanceof Error && err.name === "AbortError")) {
        if (!res.headersSent) {
          res.status(408).json({
            version: 1,
            id: stepReq.id,
            done: true, succeeded: false,
            ...(stepReq.phase === "verify" ? { verified: false } : {}),
            summary: "Reasoning timed out or cancelled",
          });
        }
        return;
      }

      const status = (err as Error & { status?: number })?.status;
      const httpCode = status === 429 ? 429 : 502;
      if (!res.headersSent) {
        res.status(httpCode).json({
          version: 1,
          id: stepReq.id,
          done: true, succeeded: false,
          ...(stepReq.phase === "verify" ? { verified: false } : {}),
          summary: status === 429 ? "Reasoning provider rate limit reached" : "Reasoning provider unavailable",
        });
      }
    } finally {
      req.off("aborted", onAborted);
    }
  });

  metrics.recordColdStart(performance.now() - bootStart);

  return {
    app,
    authStore,
    sessionStore,
    metrics,
    router,
    close: () => {
      authStore.close();
    },
  };
}
