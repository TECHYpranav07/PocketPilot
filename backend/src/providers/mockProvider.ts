import type { ReasoningInput, ReasoningOutput, ReasoningProvider } from "./types.js";

export type MockResponder = (input: ReasoningInput, signal: AbortSignal) => Promise<ReasoningOutput> | ReasoningOutput;

/**
 * Deterministic mock provider for automated testing of every failure mode:
 * invalid JSON, prompt injection, rate limits, timeouts, recovery, and multi-step sessions.
 */
export class MockReasoningProvider implements ReasoningProvider {
  readonly name = "mock";
  readonly supportsVision = true;
  readonly isExternalCloud = false;
  public calls: ReasoningInput[] = [];

  constructor(private responder?: MockResponder) {}

  setResponder(responder: MockResponder): void {
    this.responder = responder;
  }

  isAvailable(): boolean {
    return true;
  }

  async reason(input: ReasoningInput, signal: AbortSignal): Promise<ReasoningOutput> {
    this.calls.push(input);
    if (signal.aborted) {
      const err = new Error("Aborted");
      err.name = "AbortError";
      throw err;
    }
    if (this.responder) {
      return await this.responder(input, signal);
    }

    const firstClickable = input.unifiedScreen.controls.find((c) => c.click);
    if (input.request.phase === "verify") {
      return {
        done: true,
        verified: input.request.local_change,
        summary: input.request.local_change ? "Action verified" : "No visible change",
        providerName: this.name,
        tier: input.tier,
        inferenceMs: 5,
      };
    }
    if (firstClickable) {
      return {
        done: false,
        summary: `Tap ${firstClickable.label}`,
        step: { type: "click", node_id: firstClickable.id },
        providerName: this.name,
        tier: input.tier,
        inferenceMs: 5,
      };
    }
    return {
      done: true,
      summary: "No actionable control visible",
      providerName: this.name,
      tier: input.tier,
      inferenceMs: 5,
    };
  }
}
