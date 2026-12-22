import type { BackendConfig } from "../config.js";
import type { StepRequest, StepResponse, UnifiedScreen } from "../protocol.js";
import { validateAndGroundStep } from "../protocol.js";
import type { EphemeralSession } from "../sessionStore.js";
import { GeminiInteractionsProvider } from "./geminiProvider.js";
import { LocalDeterministicProvider, LocalNotApplicableError } from "./localDeterministic.js";
import { MockReasoningProvider } from "./mockProvider.js";
import { OpenAiCompatibleProvider } from "./openaiCompatible.js";
import type { ModelTier, ReasoningInput, ReasoningOutput, ReasoningProvider } from "./types.js";

export interface RouterResult {
  response: StepResponse;
  provider: string;
  tier: ModelTier;
  inferenceMs: number;
  succeeded: boolean;
}

function isRetryableError(err: unknown): boolean {
  if (!(err instanceof Error)) return false;
  if (err.name === "AbortError") return false;
  const status = (err as Error & { status?: number }).status;
  if (status === 429 || (status !== undefined && status >= 500 && status <= 599)) return true;
  const msg = err.message.toLowerCase();
  return msg.includes("429") || msg.includes("rate limit") || msg.includes("temporarily unavailable") || msg.includes("fetch failed");
}

function sleep(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) {
      reject(Object.assign(new Error("Aborted"), { name: "AbortError" }));
      return;
    }
    const timer = setTimeout(resolve, ms);
    signal.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        reject(Object.assign(new Error("Aborted"), { name: "AbortError" }));
      },
      { once: true },
    );
  });
}

export class ProviderRouter {
  private readonly local = new LocalDeterministicProvider();
  private readonly primaryAi: ReasoningProvider | null;
  private readonly fallbackAi: ReasoningProvider | null;

  constructor(
    private readonly config: BackendConfig,
    customProvider?: ReasoningProvider,
  ) {
    if (customProvider) {
      this.primaryAi = customProvider;
      this.fallbackAi = null;
      return;
    }

    const gemini = new GeminiInteractionsProvider({
      apiKey: config.geminiApiKey,
      fastModel: config.geminiFastModel,
      advancedModel: config.geminiAdvancedModel,
      allowExternalScreenshots: config.allowExternalScreenshotProvider,
    });

    const ollama = new OpenAiCompatibleProvider({
      name: "ollama",
      baseUrl: config.localLlmBaseUrl,
      fastModel: config.localFastModel,
      visionModel: config.localVisionModel,
      isExternalCloud: false,
    });

    const openaiCompat = new OpenAiCompatibleProvider({
      name: "openai-compatible",
      baseUrl: config.openaiCompatBaseUrl,
      apiKey: config.openaiCompatApiKey || undefined,
      fastModel: config.openaiCompatFastModel,
      visionModel: config.openaiCompatVisionModel,
      isExternalCloud: !/^https?:\/\/(127\.0\.0\.1|localhost|\[::1\])(?::\d+)?/i.test(config.openaiCompatBaseUrl),
    });

    switch (config.reasoningProvider) {
      case "local":
        this.primaryAi = null;
        this.fallbackAi = null;
        break;
      case "mock":
        this.primaryAi = new MockReasoningProvider();
        this.fallbackAi = null;
        break;
      case "ollama":
        this.primaryAi = ollama;
        this.fallbackAi = null;
        break;
      case "openai_compatible":
        this.primaryAi = openaiCompat.isAvailable() ? openaiCompat : null;
        this.fallbackAi = null;
        break;
      case "gemini":
        this.primaryAi = gemini.isAvailable() ? gemini : null;
        this.fallbackAi = null;
        break;
      case "auto":
      default:
        // Zero-budget & privacy-first order:
        // 1) Configured Gemini server key (free-tier default models) or self-hosted OpenAI-compat / local Ollama
        if (openaiCompat.isAvailable()) {
          this.primaryAi = openaiCompat;
          this.fallbackAi = gemini.isAvailable() ? gemini : null;
        } else if (gemini.isAvailable()) {
          this.primaryAi = gemini;
          this.fallbackAi = null;
        } else {
          this.primaryAi = ollama;
          this.fallbackAi = null;
        }
        break;
    }
  }

  describeStatus(): {
    mode: string;
    localTier: string;
    primaryAi: string | null;
    fallbackAi: string | null;
    externalScreenshotsAllowed: boolean;
  } {
    return {
      mode: this.config.reasoningProvider,
      localTier: this.local.name,
      primaryAi: this.primaryAi?.isAvailable() ? this.primaryAi.name : null,
      fallbackAi: this.fallbackAi?.isAvailable() ? this.fallbackAi.name : null,
      externalScreenshotsAllowed: this.config.allowExternalScreenshotProvider,
    };
  }

  private selectTier(req: StepRequest, unified: UnifiedScreen, isRecovery: boolean): { tier: ModelTier; includeImage: boolean } {
    const sparseControls = unified.controls.filter((c) => c.label.trim().length > 0).length < 3;
    const visualCue = /\b(icon|image|photo|picture|video|reel|second|third|first|this|that|summarize|explain|what(?:'s| is) on)\b/i.test(
      req.goal,
    );
    const hasJpeg = Boolean(req.jpeg);

    if (isRecovery || sparseControls || (visualCue && hasJpeg) || (req.phase === "verify" && !req.local_change && hasJpeg)) {
      return { tier: "advanced", includeImage: hasJpeg };
    }
    return { tier: "fast", includeImage: false };
  }

  private async invokeWithTimeoutAndRetry(
    provider: ReasoningProvider,
    input: ReasoningInput,
    parentSignal: AbortSignal,
  ): Promise<ReasoningOutput> {
    let lastError: unknown;
    const attempts = 1 + this.config.maxProviderRetries;

    for (let attempt = 0; attempt < attempts; attempt++) {
      if (parentSignal.aborted) {
        throw Object.assign(new Error("Request cancelled"), { name: "AbortError" });
      }
      const controller = new AbortController();
      const onParentAbort = () => controller.abort();
      parentSignal.addEventListener("abort", onParentAbort, { once: true });
      const timer = setTimeout(() => controller.abort(), this.config.providerTimeoutMs);

      try {
        return await provider.reason(input, controller.signal);
      } catch (err) {
        lastError = err;
        if (parentSignal.aborted || attempt + 1 >= attempts || !isRetryableError(err)) {
          throw err;
        }
        await sleep(300 * (attempt + 1), parentSignal);
      } finally {
        clearTimeout(timer);
        parentSignal.removeEventListener("abort", onParentAbort);
      }
    }

    throw lastError ?? new Error("Provider call failed");
  }

  async decide(
    req: StepRequest,
    unified: UnifiedScreen,
    session: EphemeralSession,
    capabilities: ReadonlySet<string>,
    screenDigest: string,
    isLoopDuplicate: (step: NonNullable<StepResponse["step"]>) => boolean,
    parentSignal: AbortSignal,
  ): Promise<RouterResult> {
    const isRecovery = req.phase === "verify" && !req.local_change && session.recoveryAttempts === 0;

    // Tier 0: Local deterministic reasoning (instant, ₹0, zero external upload)
    try {
      const localInput: ReasoningInput = {
        request: req,
        unifiedScreen: unified,
        session,
        capabilities,
        tier: "local",
        isRecovery: false,
        includeImage: false,
      };
      const localOut = await this.local.reason(localInput, parentSignal);
      return this.finalizeOutput(localOut, req, capabilities, isLoopDuplicate);
    } catch (err) {
      if (!(err instanceof LocalNotApplicableError)) {
        throw err;
      }
    }

    // Tier 1 / Tier 2: Configured AI provider
    const provider = this.primaryAi?.isAvailable() ? this.primaryAi : this.fallbackAi?.isAvailable() ? this.fallbackAi : null;
    if (!provider) {
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          ...(req.phase === "verify" ? { verified: false } : {}),
          summary: "No AI reasoning provider configured for complex visual step",
          meta: {
            tier: "local",
            provider: "none",
            inference_ms: 0,
          },
        },
        provider: "none",
        tier: "local",
        inferenceMs: 0,
        succeeded: false,
      };
    }

    const { tier, includeImage } = this.selectTier(req, unified, isRecovery);
    const aiInput: ReasoningInput = {
      request: req,
      unifiedScreen: unified,
      session,
      capabilities,
      tier,
      isRecovery,
      includeImage,
    };

    const out = await this.invokeWithTimeoutAndRetry(provider, aiInput, parentSignal);
    return this.finalizeOutput(out, req, capabilities, isLoopDuplicate, isRecovery);
  }

  private finalizeOutput(
    out: ReasoningOutput,
    req: StepRequest,
    capabilities: ReadonlySet<string>,
    isLoopDuplicate: (step: NonNullable<StepResponse["step"]>) => boolean,
    isRecovery = false,
  ): RouterResult {
    const verifying = req.phase === "verify";

    if (out.rawMalformed) {
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          ...(verifying ? { verified: false } : {}),
          summary: "Model returned invalid structured output",
          meta: {
            tier: out.tier,
            provider: out.providerName,
            inference_ms: out.inferenceMs,
          },
        },
        provider: out.providerName,
        tier: out.tier,
        inferenceMs: out.inferenceMs,
        succeeded: false,
      };
    }

    if (out.done || !out.step) {
      const summary = out.summary.trim().slice(0, 180) || (verifying ? "Verification ended" : "Task stopped");
      const verified = verifying ? Boolean(out.verified) : undefined;
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          ...(verifying ? { verified } : {}),
          summary,
          meta: {
            tier: out.tier,
            provider: out.providerName,
            inference_ms: out.inferenceMs,
            ...(isRecovery ? { recovery: true } : {}),
          },
        },
        provider: out.providerName,
        tier: out.tier,
        inferenceMs: out.inferenceMs,
        succeeded: out.done && (!verifying || Boolean(verified)),
      };
    }

    // Strict grounding, capability & anti-injection check on proposed step
    const validation = validateAndGroundStep(out.step, req, capabilities);
    if (!validation.valid) {
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          ...(verifying ? { verified: false } : {}),
          summary: `Blocked unsafe or invalid step: ${validation.reason}`.slice(0, 180),
          meta: {
            tier: out.tier,
            provider: out.providerName,
            inference_ms: out.inferenceMs,
          },
        },
        provider: out.providerName,
        tier: out.tier,
        inferenceMs: out.inferenceMs,
        succeeded: false,
      };
    }

    // Loop prevention: refuse to repeat an identical step on the same screen state
    if (isLoopDuplicate(validation.step)) {
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          ...(verifying ? { verified: false } : {}),
          summary: "Repeated action blocked to prevent loop",
          meta: {
            tier: out.tier,
            provider: out.providerName,
            inference_ms: out.inferenceMs,
          },
        },
        provider: out.providerName,
        tier: out.tier,
        inferenceMs: out.inferenceMs,
        succeeded: false,
      };
    }

    // On verify phase, only return a follow-up step if verification succeeded OR a safe non-loop recovery is active
    const verifiedFlag = verifying ? Boolean(out.verified) : undefined;
    if (verifying && verifiedFlag === false && !isRecovery) {
      return {
        response: {
          version: 1,
          id: req.id,
          done: true,
          verified: false,
          summary: out.summary.trim().slice(0, 180) || "Previous step could not be verified",
          meta: {
            tier: out.tier,
            provider: out.providerName,
            inference_ms: out.inferenceMs,
          },
        },
        provider: out.providerName,
        tier: out.tier,
        inferenceMs: out.inferenceMs,
        succeeded: false,
      };
    }

    return {
      response: {
        version: 1,
        id: req.id,
        done: false,
        ...(verifying ? { verified: true } : {}),
        ...(out.summary.trim() ? { summary: out.summary.trim().slice(0, 180) } : {}),
        step: validation.step,
        meta: {
          tier: out.tier,
          provider: out.providerName,
          inference_ms: out.inferenceMs,
          ...(isRecovery ? { recovery: true } : {}),
        },
      },
      provider: out.providerName,
      tier: out.tier,
      inferenceMs: out.inferenceMs,
      succeeded: true,
    };
  }
}
