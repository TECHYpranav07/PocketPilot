import type { AgentStep, UnifiedControl, UnifiedScreen } from "../protocol.js";
import type { ReasoningInput, ReasoningOutput, ReasoningProvider } from "./types.js";

const CALCULATOR_OP_ALIASES: Record<string, string[]> = {
  "+": ["+", "plus", "add"],
  "-": ["-", "−", "minus", "subtract"],
  "*": ["×", "*", "x", "multiply", "times"],
  "/": ["÷", "/", "divide"],
  "=": ["=", "equals", "equal"],
  ".": [".", "point", "dot"],
};

function normalizeMathExpression(raw: string): string {
  return raw
    .toLowerCase()
    .replace(/\bplus\b/g, "+")
    .replace(/\bminus\b/g, "-")
    .replace(/\b(?:times|multiplied by|into)\b/g, "*")
    .replace(/\b(?:divided by|over)\b/g, "/")
    .replace(/[×x]/g, "*")
    .replace(/÷/g, "/")
    .replace(/−/g, "-")
    .replace(/\s+/g, "");
}

function extractMathSequence(goal: string): string[] | null {
  const match = goal.match(
    /(?:calculate|compute|solve|type|enter|what(?:'s| is))\s+([0-9.\s]+(?:\s*(?:\+|-|\*|\/|×|÷|plus|minus|times|divided by|into)\s*[0-9.\s]+)+)/i,
  );
  if (!match?.[1]) return null;
  const normalized = normalizeMathExpression(match[1]);
  if (!/^[0-9]+(?:\.[0-9]+)?(?:[+\-*/][0-9]+(?:\.[0-9]+)?)+$/.test(normalized)) return null;
  const tokens = normalized.split("");
  if (/\b(?:calculate|compute|solve|what(?:'s| is))\b/i.test(goal)) {
    tokens.push("=");
  }
  return tokens;
}

function findKeypadButton(screen: UnifiedScreen, token: string): UnifiedControl | null {
  const aliases = CALCULATOR_OP_ALIASES[token] ?? [token];
  const candidates = screen.controls.filter((c) => {
    if (!c.click || c.edit) return false;
    const labels = [c.label, ...c.ocrText].map((s) => s.trim().toLowerCase());
    return aliases.some((alias) => labels.includes(alias.toLowerCase()));
  });
  return candidates.length === 1 ? (candidates[0] ?? null) : null;
}

function extractDisplayedExpression(screen: UnifiedScreen): string {
  const displayControl = screen.controls.find(
    (c) =>
      c.edit ||
      /formula|result|display|calc_edt|expression/i.test(c.resourceId ?? "") ||
      (c.region === "T" && /^[0-9+\-×÷*/.=,\s]+$/.test(c.label)),
  );
  if (displayControl) {
    const text = displayControl.label || displayControl.ocrText.join(" ");
    return normalizeMathExpression(text.replace(/,/g, ""));
  }
  const topOcr = screen.unmatchedOcr.find((o) => o.region === "T" && /[0-9]/.test(o.text));
  return topOcr ? normalizeMathExpression(topOcr.text.replace(/,/g, "")) : "";
}

function findSingleControlByLabel(screen: UnifiedScreen, query: string): UnifiedControl | null {
  const q = query.trim().toLowerCase();
  if (!q) return null;
  const exact = screen.controls.filter((c) => {
    if (!c.click) return false;
    const allLabels = [c.label, ...c.ocrText].map((s) => s.trim().toLowerCase());
    return allLabels.some((lbl) => lbl === q || lbl.split(",")[0]?.trim() === q);
  });
  return exact.length === 1 ? (exact[0] ?? null) : null;
}

/**
 * Tier-0 deterministic local reasoning engine (<10ms, ₹0 cost, zero external API calls).
 * Handles unambiguous keypad/calculator flows, single-target OCR/Accessibility taps,
 * already-selected tab completion, and local post-action verification.
 */
export class LocalDeterministicProvider implements ReasoningProvider {
  readonly name = "local-deterministic";
  readonly supportsVision = false;
  readonly isExternalCloud = false;

  isAvailable(): boolean {
    return true;
  }

  async reason(input: ReasoningInput, _signal: AbortSignal): Promise<ReasoningOutput> {
    const start = performance.now();
    const { request, unifiedScreen } = input;
    const goal = request.goal.trim();
    const lower = goal.toLowerCase();

    // 1. Generalizable keypad / calculator expression handling
    const mathTokens = extractMathSequence(goal);
    if (mathTokens && findKeypadButton(unifiedScreen, "7") && findKeypadButton(unifiedScreen, "+")) {
      const currentExpr = extractDisplayedExpression(unifiedScreen);
      const exprWithoutEq = mathTokens.filter((t) => t !== "=").join("");
      const wantsEval = mathTokens[mathTokens.length - 1] === "=";

      // Evaluate expected numerical result safely without eval()
      const expectedResult = safeEvaluateSimpleMath(exprWithoutEq);

      if (wantsEval && expectedResult !== null && currentExpr === expectedResult) {
        return {
          done: true,
          verified: request.phase === "verify" ? true : undefined,
          summary: `Calculated ${exprWithoutEq} = ${expectedResult}`,
          providerName: this.name,
          tier: "local",
          inferenceMs: Math.round(performance.now() - start),
        };
      }

      if (!wantsEval && currentExpr === exprWithoutEq) {
        return {
          done: true,
          verified: request.phase === "verify" ? true : undefined,
          summary: `Entered ${exprWithoutEq}`,
          providerName: this.name,
          tier: "local",
          inferenceMs: Math.round(performance.now() - start),
        };
      }

      // If current display is a valid prefix of target expression, press the next token
      const nextIndex = currentExpr.length;
      if (exprWithoutEq.startsWith(currentExpr) && nextIndex < mathTokens.length) {
        const nextToken = mathTokens[nextIndex];
        const btn = nextToken ? findKeypadButton(unifiedScreen, nextToken) : null;
        if (btn) {
          const verified =
            request.phase === "verify"
              ? request.local_change || currentExpr.length > 0
              : undefined;
          return {
            done: false,
            verified,
            summary: `Tap ${nextToken}`,
            step: { type: "click", node_id: btn.id },
            providerName: this.name,
            tier: "local",
            inferenceMs: Math.round(performance.now() - start),
          };
        }
      }
    }

    // 2. Direct single-target tap / enter digit on keypad (e.g., "Tap number 7", "Enter the number seven")
    const digitMap: Record<string, string> = {
      zero: "0", one: "1", two: "2", three: "3", four: "4",
      five: "5", six: "6", seven: "7", eight: "8", nine: "9",
    };
    const tapDigitMatch = lower.match(
      /^(?:tap|click|press|enter)(?: the)?(?: number| digit)?\s+(0|1|2|3|4|5|6|7|8|9|zero|one|two|three|four|five|six|seven|eight|nine)(?:\s+using.*)?$/,
    );
    if (tapDigitMatch?.[1]) {
      const digit = digitMap[tapDigitMatch[1]] ?? tapDigitMatch[1];
      const expr = extractDisplayedExpression(unifiedScreen);
      if (request.phase === "verify") {
        const entered = expr.includes(digit);
        return {
          done: true,
          verified: entered,
          summary: entered ? `Entered ${digit}` : `Digit ${digit} not visible in display`,
          providerName: this.name,
          tier: "local",
          inferenceMs: Math.round(performance.now() - start),
        };
      }
      const btn = findKeypadButton(unifiedScreen, digit) ?? findSingleControlByLabel(unifiedScreen, digit);
      if (btn) {
        return {
          done: false,
          summary: `Tap ${digit}`,
          step: { type: "click", node_id: btn.id },
          providerName: this.name,
          tier: "local",
          inferenceMs: Math.round(performance.now() - start),
        };
      }
    }

    // 3. Direct tab / section navigation (e.g., "Go to Stopwatch", "Open Clock and navigate to Stopwatch")
    const navMatch = lower.match(/(?:go to|navigate to|switch to|open)(?: the)?\s+([a-z0-9 ]{2,24}?)(?:\s+tab|\s+section)?$/);
    if (navMatch?.[1]) {
      const targetName = navMatch[1].trim();
      const matched = findSingleControlByLabel(unifiedScreen, targetName);
      if (matched) {
        if (matched.selected) {
          return {
            done: true,
            verified: request.phase === "verify" ? true : undefined,
            summary: `Opened ${matched.label}`,
            providerName: this.name,
            tier: "local",
            inferenceMs: Math.round(performance.now() - start),
          };
        }
        if (request.phase === "plan") {
          const step: AgentStep = { type: "click", node_id: matched.id };
          return {
            done: false,
            summary: `Tap ${matched.label}`,
            step,
            providerName: this.name,
            tier: "local",
            inferenceMs: Math.round(performance.now() - start),
          };
        }
      }
    }

    // 4. Local deterministic fallback signal: cannot solve locally -> router escalates to AI tier
    throw new LocalNotApplicableError();
  }
}

export class LocalNotApplicableError extends Error {
  constructor() {
    super("Goal requires AI reasoning");
    this.name = "LocalNotApplicableError";
  }
}

/**
 * Pure arithmetic evaluator for simple binary/chained + - * / expressions (no eval/Function).
 */
function safeEvaluateSimpleMath(expr: string): string | null {
  const tokens = expr.match(/\d+(?:\.\d+)?|[+\-*/]/g);
  if (!tokens || tokens.join("") !== expr || tokens.length < 3 || tokens.length % 2 === 0) {
    return null;
  }
  const nums: number[] = [];
  const ops: string[] = [];

  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i]!;
    if (i % 2 === 0) {
      const n = Number(tok);
      if (!Number.isFinite(n)) return null;
      if (ops.length > 0 && (ops[ops.length - 1] === "*" || ops[ops.length - 1] === "/")) {
        const op = ops.pop()!;
        const prev = nums.pop()!;
        if (op === "/" && n === 0) return null;
        nums.push(op === "*" ? prev * n : prev / n);
      } else {
        nums.push(n);
      }
    } else {
      ops.push(tok);
    }
  }

  let acc = nums[0] ?? 0;
  for (let i = 0; i < ops.length; i++) {
    const rhs = nums[i + 1] ?? 0;
    acc = ops[i] === "+" ? acc + rhs : acc - rhs;
  }
  if (!Number.isFinite(acc)) return null;
  return Number.isInteger(acc) ? String(acc) : String(Number(acc.toFixed(6)));
}
