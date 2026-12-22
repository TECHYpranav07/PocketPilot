import { GoogleGenAI } from "@google/genai";
import {
  buildUntrustedPromptPayload,
  extractJsonObject,
  STRUCTURED_AGENT_JSON_SCHEMA,
  type ReasoningInput,
  type ReasoningOutput,
  type ReasoningProvider,
} from "./types.js";
import type { AgentStep } from "../protocol.js";

export interface GeminiProviderOptions {
  apiKey: string;
  fastModel: string;
  advancedModel: string;
  allowExternalScreenshots: boolean;
}

/**
 * Optional server-side Gemini multimodal adapter using the official @google/genai
 * Interactions API (`ai.interactions.create`) with `store: false` for zero retention.
 */
export class GeminiInteractionsProvider implements ReasoningProvider {
  readonly name = "gemini";
  readonly supportsVision = true;
  readonly isExternalCloud = true;
  private readonly ai: GoogleGenAI | null;

  constructor(private readonly opts: GeminiProviderOptions) {
    this.ai = opts.apiKey
      ? new GoogleGenAI({
          apiKey: opts.apiKey,
          httpOptions: { headers: { "User-Agent": "aistudio-build" } },
        })
      : null;
  }

  isAvailable(): boolean {
    return this.ai !== null;
  }

  async reason(input: ReasoningInput, signal: AbortSignal): Promise<ReasoningOutput> {
    if (!this.ai) {
      throw new Error("Gemini API key is not configured on the server");
    }

    const start = performance.now();
    const { systemInstruction, userPrompt } = buildUntrustedPromptPayload(input);
    const useAdvanced = input.tier === "advanced" || input.isRecovery || (input.includeImage && this.opts.allowExternalScreenshots);
    const model = useAdvanced ? this.opts.advancedModel : this.opts.fastModel;

    // Never transmit screenshots to external cloud unless explicitly permitted by config
    const sendImage = Boolean(input.includeImage && input.request.jpeg && this.opts.allowExternalScreenshots);

    const blocks: Array<{ type: "image"; mime_type: string; data: string } | { type: "text"; text: string }> = [];
    if (sendImage && input.request.jpeg) {
      blocks.push({
        type: "image",
        mime_type: "image/jpeg",
        data: input.request.jpeg,
      });
    }
    blocks.push({
      type: "text",
      text: userPrompt,
    });

    const thinkingLevel = model === "gemini-3.5-flash-lite" ? "minimal" : "low";

    const interaction = await this.ai.interactions.create(
      {
        model,
        input: blocks,
        system_instruction: systemInstruction,
        generation_config: {
          thinking_level: thinkingLevel,
        },
        response_format: {
          type: "text",
          mime_type: "application/json",
          schema: STRUCTURED_AGENT_JSON_SCHEMA as unknown as Record<string, unknown>,
        },
        store: false,
      },
      { signal },
    );

    const rawText = interaction.output_text ?? "";
    const parsed = extractJsonObject(rawText);
    const inferenceMs = Math.round(performance.now() - start);

    if (!parsed) {
      return {
        done: true,
        verified: input.request.phase === "verify" ? false : undefined,
        summary: "Model returned invalid JSON",
        providerName: `gemini:${model}`,
        tier: input.tier,
        inferenceMs,
        rawMalformed: true,
      };
    }

    return {
      done: Boolean(parsed.done),
      verified: typeof parsed.verified === "boolean" ? parsed.verified : undefined,
      summary: typeof parsed.summary === "string" ? parsed.summary.slice(0, 180) : "",
      step: parsed.step as AgentStep | undefined,
      providerName: `gemini:${model}`,
      tier: input.tier,
      inferenceMs,
    };
  }
}
