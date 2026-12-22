import {
  buildUntrustedPromptPayload,
  extractJsonObject,
  type ReasoningInput,
  type ReasoningOutput,
  type ReasoningProvider,
} from "./types.js";
import type { AgentStep } from "../protocol.js";

export interface OpenAiCompatibleOptions {
  name: string;
  baseUrl: string;
  apiKey?: string;
  fastModel: string;
  visionModel: string;
  isExternalCloud: boolean;
}

/**
 * Provider-independent adapter for self-hosted open-source inference servers
 * (Ollama /v1/chat/completions, llama.cpp server, vLLM, LM Studio) or compatible endpoints.
 */
export class OpenAiCompatibleProvider implements ReasoningProvider {
  readonly name: string;
  readonly supportsVision = true;
  readonly isExternalCloud: boolean;

  constructor(private readonly opts: OpenAiCompatibleOptions) {
    this.name = opts.name;
    this.isExternalCloud = opts.isExternalCloud;
  }

  isAvailable(): boolean {
    return this.opts.baseUrl.length > 0;
  }

  async reason(input: ReasoningInput, signal: AbortSignal): Promise<ReasoningOutput> {
    const start = performance.now();
    const { systemInstruction, userPrompt } = buildUntrustedPromptPayload(input);
    const model = input.includeImage || input.tier === "advanced" ? this.opts.visionModel : this.opts.fastModel;

    const userContent: Array<Record<string, unknown>> = [{ type: "text", text: userPrompt }];
    if (input.includeImage && input.request.jpeg) {
      userContent.push({
        type: "image_url",
        image_url: { url: `data:image/jpeg;base64,${input.request.jpeg}` },
      });
    }

    const endpoint = this.opts.baseUrl.endsWith("/v1")
      ? `${this.opts.baseUrl}/chat/completions`
      : `${this.opts.baseUrl}/v1/chat/completions`;

    const headers: Record<string, string> = {
      "Content-Type": "application/json",
    };
    if (this.opts.apiKey) {
      headers.Authorization = `Bearer ${this.opts.apiKey}`;
    }

    const res = await fetch(endpoint, {
      method: "POST",
      headers,
      signal,
      body: JSON.stringify({
        model,
        temperature: 0.1,
        max_tokens: 280,
        response_format: { type: "json_object" },
        messages: [
          { role: "system", content: systemInstruction },
          { role: "user", content: userContent },
        ],
      }),
    });

    if (!res.ok) {
      const err = new Error(`Self-hosted model server returned HTTP ${res.status}`);
      (err as Error & { status?: number }).status = res.status;
      throw err;
    }

    const data = (await res.json()) as {
      choices?: Array<{ message?: { content?: string } }>;
    };
    const rawText = data.choices?.[0]?.message?.content ?? "";
    const parsed = extractJsonObject(rawText);
    const inferenceMs = Math.round(performance.now() - start);

    if (!parsed) {
      return {
        done: true,
        verified: input.request.phase === "verify" ? false : undefined,
        summary: "Model returned invalid JSON",
        providerName: `${this.name}:${model}`,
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
      providerName: `${this.name}:${model}`,
      tier: input.tier,
      inferenceMs,
    };
  }
}
