import crypto from "node:crypto";
import path from "node:path";

export type ReasoningProviderMode =
  | "auto"
  | "local"
  | "ollama"
  | "openai_compatible"
  | "gemini"
  | "mock";

export interface BackendConfig {
  port: number;
  nodeEnv: string;
  reasoningProvider: ReasoningProviderMode;
  localLlmBaseUrl: string;
  localFastModel: string;
  localVisionModel: string;
  openaiCompatBaseUrl: string;
  openaiCompatApiKey: string;
  openaiCompatFastModel: string;
  openaiCompatVisionModel: string;
  geminiApiKey: string;
  geminiFastModel: string;
  geminiAdvancedModel: string;
  allowExternalScreenshotProvider: boolean;
  authDbPath: string;
  pairingAdminSecret: string;
  tokenSigningSecret: string;
  pairingCodeTtlSeconds: number;
  accessTokenTtlSeconds: number;
  sessionTtlMs: number;
  maxActiveSessions: number;
  rateLimitWindowMs: number;
  rateLimitMaxRequests: number;
  providerTimeoutMs: number;
  maxProviderRetries: number;
  allowedOrigins: string[];
  requireHttpsHeader: boolean;
}

const VALID_PROVIDERS: ReadonlySet<ReasoningProviderMode> = new Set([
  "auto",
  "local",
  "ollama",
  "openai_compatible",
  "gemini",
  "mock",
]);

function parsePositiveInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw) return fallback;
  const parsed = Number.parseInt(raw, 10);
  if (!Number.isFinite(parsed) || parsed < min || parsed > max) return fallback;
  return parsed;
}

function parseBoolean(raw: string | undefined, fallback: boolean): boolean {
  if (raw === undefined || raw.trim() === "") return fallback;
  const normalized = raw.trim().toLowerCase();
  if (normalized === "true" || normalized === "1" || normalized === "yes") return true;
  if (normalized === "false" || normalized === "0" || normalized === "no") return false;
  return fallback;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): BackendConfig {
  const rawProvider = (env.REASONING_PROVIDER ?? "auto").trim().toLowerCase() as ReasoningProviderMode;
  const reasoningProvider: ReasoningProviderMode = VALID_PROVIDERS.has(rawProvider) ? rawProvider : "auto";

  const allowedOrigins = (env.ALLOWED_ORIGINS ?? "")
    .split(",")
    .map((o) => o.trim())
    .filter((o) => o.length > 0 && o !== "*");

  const dbPathRaw = (env.AUTH_DB_PATH ?? "./backend/data/pocketpilot-auth.sqlite").trim();
  const authDbPath = dbPathRaw === ":memory:" ? ":memory:" : path.resolve(dbPathRaw);

  const signingSecret = (env.TOKEN_SIGNING_SECRET ?? "").trim() || crypto.randomBytes(32).toString("hex");
  const nodeEnv = (env.NODE_ENV ?? "development").trim();

  return {
    port: parsePositiveInt(env.PORT, 3000, 1, 65535),
    nodeEnv,
    reasoningProvider,
    localLlmBaseUrl: (env.LOCAL_LLM_BASE_URL ?? "http://127.0.0.1:11434").trim().replace(/\/+$/, ""),
    localFastModel: (env.LOCAL_FAST_MODEL ?? "qwen2.5:3b").trim(),
    localVisionModel: (env.LOCAL_VISION_MODEL ?? "qwen2.5vl:7b").trim(),
    openaiCompatBaseUrl: (env.OPENAI_COMPAT_BASE_URL ?? "").trim().replace(/\/+$/, ""),
    openaiCompatApiKey: (env.OPENAI_COMPAT_API_KEY ?? "").trim(),
    openaiCompatFastModel: (env.OPENAI_COMPAT_FAST_MODEL ?? "qwen2.5:3b").trim(),
    openaiCompatVisionModel: (env.OPENAI_COMPAT_VISION_MODEL ?? "qwen2.5vl:7b").trim(),
    geminiApiKey: (env.GEMINI_API_KEY ?? "").trim(),
    geminiFastModel: (env.GEMINI_FAST_MODEL ?? "gemini-3.5-flash-lite").trim(),
    geminiAdvancedModel: (env.GEMINI_ADVANCED_MODEL ?? "gemini-helium").trim(),
    allowExternalScreenshotProvider: parseBoolean(env.ALLOW_EXTERNAL_SCREENSHOT_PROVIDER, false),
    authDbPath,
    pairingAdminSecret: (env.PAIRING_ADMIN_SECRET ?? "").trim(),
    tokenSigningSecret: signingSecret,
    pairingCodeTtlSeconds: parsePositiveInt(env.PAIRING_CODE_TTL_SECONDS, 300, 60, 900),
    accessTokenTtlSeconds: parsePositiveInt(env.ACCESS_TOKEN_TTL_SECONDS, 900, 60, 3600),
    sessionTtlMs: parsePositiveInt(env.SESSION_TTL_MS, 180_000, 30_000, 900_000),
    maxActiveSessions: parsePositiveInt(env.MAX_ACTIVE_SESSIONS, 500, 10, 5000),
    rateLimitWindowMs: parsePositiveInt(env.RATE_LIMIT_WINDOW_MS, 60_000, 1_000, 300_000),
    rateLimitMaxRequests: parsePositiveInt(env.RATE_LIMIT_MAX_REQUESTS, 30, 1, 600),
    providerTimeoutMs: parsePositiveInt(env.PROVIDER_TIMEOUT_MS ?? env.GEMINI_TIMEOUT_MS, 6800, 500, 15_000),
    maxProviderRetries: parsePositiveInt(env.MAX_PROVIDER_RETRIES ?? env.MAX_GEMINI_RETRIES, 1, 0, 3),
    allowedOrigins,
    requireHttpsHeader: nodeEnv === "production" && parseBoolean(env.REQUIRE_HTTPS, true),
  };
}
