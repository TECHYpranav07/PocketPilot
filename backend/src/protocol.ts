import { z } from "zod";
import { BLOCKED_PACKAGES, containsSensitiveText, sanitizeUntrustedLabel } from "./privacy.js";

export const MAX_RESPONSE_BYTES = 16_384;

export const V1_STEP_TYPES = ["click", "point", "type", "scroll", "system", "open"] as const;
export const EXTENDED_CAPABILITIES = [
  "open_app",
  "click",
  "type",
  "focus",
  "scroll",
  "swipe",
  "back",
  "wait",
  "read_screen",
  "verify",
  "request_confirmation",
  "complete",
  "stop",
] as const;

export type ExtendedCapability = (typeof EXTENDED_CAPABILITIES)[number];

export const BoxSchema = z
  .tuple([
    z.number().int().min(0).max(1000),
    z.number().int().min(0).max(1000),
    z.number().int().min(0).max(1000),
    z.number().int().min(0).max(1000),
  ])
  .refine(([l, t, r, b]) => r > l && b > t, { message: "Box must have positive area" });

export const ControlSchema = z.object({
  id: z.number().int().min(1),
  label: z.string().max(160),
  click: z.boolean(),
  edit: z.boolean(),
  selected: z.boolean(),
  scroll: z.boolean(),
  box: BoxSchema,
  resource_id: z.string().max(120).optional(),
  content_desc: z.string().max(160).optional(),
  region: z.enum(["T", "M", "B"]).optional(),
});

export const OcrLineSchema = z.object({
  text: z.string().max(160),
  box: BoxSchema,
  confidence: z.number().min(0).max(1).optional(),
});

export const ContextTurnSchema = z.object({
  goal: z.string().max(240),
  app: z.string().max(80).optional(),
  outcome: z.string().max(240).optional(),
});

export const StepRequestSchema = z.object({
  version: z.literal(1),
  session: z.string().min(8).max(128),
  id: z.string().min(8).max(128),
  phase: z.enum(["plan", "verify"]),
  mode: z.enum(["DO", "SHOW"]),
  goal: z.string().trim().min(1).max(2000),
  package: z.string().regex(/^[A-Za-z][\w]*(?:\.[\w]+)+$/, "Invalid Android package name"),
  local_change: z.boolean(),
  previous: z.string().max(400).nullable().optional(),
  controls: z.array(ControlSchema).max(40),
  ocr: z.array(OcrLineSchema).max(60),
  jpeg: z.string().min(4).max(1_500_000).optional(),
  // Optional backward-compatible 4.0 capability negotiation & context fields
  capabilities: z.array(z.string().max(40)).max(32).optional(),
  context_turns: z.array(ContextTurnSchema).max(5).optional(),
  allowed_apps: z.array(z.string().max(100)).max(50).optional(),
  locale: z.string().max(20).optional(),
});

export type StepRequest = z.infer<typeof StepRequestSchema>;
export type ControlNode = z.infer<typeof ControlSchema>;
export type OcrLine = z.infer<typeof OcrLineSchema>;

export const ClickStepSchema = z.object({
  type: z.literal("click"),
  node_id: z.number().int().min(1),
});

export const PointStepSchema = z.object({
  type: z.literal("point"),
  x: z.number().int().min(0).max(1000),
  y: z.number().int().min(0).max(1000),
});

export const TypeStepSchema = z.object({
  type: z.literal("type"),
  node_id: z.number().int().min(1),
  text: z.string().trim().min(1).max(120),
});

export const ScrollStepSchema = z.object({
  type: z.literal("scroll"),
  direction: z.enum(["up", "down", "left", "right"]),
});

export const SystemStepSchema = z.object({
  type: z.literal("system"),
  action: z.literal("back"),
});

export const OpenStepSchema = z.object({
  type: z.literal("open"),
  app: z.string().trim().min(1).max(100),
});

// Extended negotiated steps (only returned if client explicitly advertises capability)
export const FocusStepSchema = z.object({
  type: z.literal("focus"),
  node_id: z.number().int().min(1),
});

export const WaitStepSchema = z.object({
  type: z.literal("wait"),
  ms: z.number().int().min(100).max(3000),
  target_hint: z.string().max(80).optional(),
});

export const SwipeStepSchema = z.object({
  type: z.literal("swipe"),
  direction: z.enum(["up", "down", "left", "right"]),
});

export const AnyStepSchema = z.discriminatedUnion("type", [
  ClickStepSchema,
  PointStepSchema,
  TypeStepSchema,
  ScrollStepSchema,
  SystemStepSchema,
  OpenStepSchema,
  FocusStepSchema,
  WaitStepSchema,
  SwipeStepSchema,
]);

export type AgentStep = z.infer<typeof AnyStepSchema>;

export interface StepResponse {
  version: 1;
  id: string;
  done: boolean;
  succeeded?: boolean;
  verified?: boolean;
  summary?: string;
  step?: AgentStep;
  // Optional 4.0 diagnostic metadata (ignored by strict v1 parsers if unnecessary, kept compact)
  meta?: {
    tier: "local" | "fast" | "advanced";
    provider: string;
    inference_ms: number;
    cache_hit?: boolean;
    recovery?: boolean;
  };
}

export interface UnifiedControl {
  id: number;
  label: string;
  ocrText: string[];
  click: boolean;
  edit: boolean;
  selected: boolean;
  scroll: boolean;
  box: [number, number, number, number];
  region: "T" | "M" | "B";
  areaFraction: number;
  resourceId?: string;
}

export interface UnifiedScreen {
  packageName: string;
  controls: UnifiedControl[];
  unmatchedOcr: Array<{ text: string; box: [number, number, number, number]; region: "T" | "M" | "B" }>;
  promptInjectionDetected: boolean;
}

function regionForBox(box: [number, number, number, number]): "T" | "M" | "B" {
  const cy = (box[1] + box[3]) / 2;
  if (cy < 160) return "T";
  if (cy > 820) return "B";
  return "M";
}

function boxesOverlap(a: [number, number, number, number], b: [number, number, number, number]): boolean {
  const cx = (b[0] + b[2]) / 2;
  const cy = (b[1] + b[3]) / 2;
  if (cx >= a[0] && cx <= a[2] && cy >= a[1] && cy <= a[3]) return true;
  const ix = Math.max(0, Math.min(a[2], b[2]) - Math.max(a[0], b[0]));
  const iy = Math.max(0, Math.min(a[3], b[3]) - Math.max(a[1], b[1]));
  const inter = ix * iy;
  const bArea = Math.max(1, (b[2] - b[0]) * (b[3] - b[1]));
  return inter / bArea >= 0.45;
}

/**
 * Fuses Accessibility hierarchy and ML Kit OCR lines into a unified spatial screen model.
 * Associates OCR text with overlapping controls while flagging prompt-injection payloads.
 */
export function buildUnifiedScreen(req: StepRequest): UnifiedScreen {
  let injectionFound = false;

  const unifiedControls: UnifiedControl[] = req.controls.map((c) => {
    const cleanLabel = sanitizeUntrustedLabel(c.label, 100);
    if (cleanLabel === "[UNTRUSTED_TEXT_FILTERED]") injectionFound = true;
    const areaFraction = ((c.box[2] - c.box[0]) * (c.box[3] - c.box[1])) / 1_000_000;
    return {
      id: c.id,
      label: cleanLabel,
      ocrText: [],
      click: c.click,
      edit: c.edit,
      selected: c.selected,
      scroll: c.scroll,
      box: c.box,
      region: c.region ?? regionForBox(c.box),
      areaFraction,
      resourceId: c.resource_id ? sanitizeUntrustedLabel(c.resource_id, 64) : undefined,
    };
  });

  const unmatchedOcr: UnifiedScreen["unmatchedOcr"] = [];

  for (const line of req.ocr) {
    const cleanText = sanitizeUntrustedLabel(line.text, 120);
    if (cleanText === "[UNTRUSTED_TEXT_FILTERED]") injectionFound = true;
    if (!cleanText) continue;

    // Associate OCR line with the smallest overlapping clickable/editable control
    const overlapping = unifiedControls
      .filter((c) => (c.click || c.edit) && c.areaFraction < 0.34 && boxesOverlap(c.box, line.box))
      .sort((a, b) => a.areaFraction - b.areaFraction);

    if (overlapping.length > 0 && overlapping[0]) {
      if (!overlapping[0].ocrText.includes(cleanText)) {
        overlapping[0].ocrText.push(cleanText);
      }
    } else {
      unmatchedOcr.push({
        text: cleanText,
        box: line.box,
        region: regionForBox(line.box),
      });
    }
  }

  return {
    packageName: req.package,
    controls: unifiedControls,
    unmatchedOcr,
    promptInjectionDetected: injectionFound,
  };
}

/**
 * Checks if any request field carries private/sensitive info or disallowed packages.
 */
export function checkRequestPrivacy(req: StepRequest): { allowed: boolean; reason?: string } {
  if (BLOCKED_PACKAGES.has(req.package)) {
    return { allowed: false, reason: "Protected system package cannot be processed" };
  }
  if (containsSensitiveText(req.goal)) {
    return { allowed: false, reason: "Sensitive information detected in goal" };
  }
  if (req.previous && containsSensitiveText(req.previous)) {
    return { allowed: false, reason: "Sensitive information detected in previous step" };
  }
  for (const c of req.controls) {
    if (containsSensitiveText(c.label) || (c.content_desc && containsSensitiveText(c.content_desc))) {
      return { allowed: false, reason: "Sensitive content detected in screen controls" };
    }
  }
  for (const line of req.ocr) {
    if (containsSensitiveText(line.text)) {
      return { allowed: false, reason: "Sensitive content detected in OCR text" };
    }
  }
  return { allowed: true };
}

/**
 * Resolves a point (0..1000) to a unique small clickable control (< 1/3 display area),
 * mirroring Android's Grounding.visualTarget() protection against arbitrary coordinate taps.
 */
export function resolveUniquePointControl(controls: ControlNode[], x: number, y: number): ControlNode | null {
  if (x < 0 || x > 1000 || y < 0 || y > 1000) return null;
  const hits = controls.filter((c) => {
    if (!c.click) return false;
    const [l, t, r, b] = c.box;
    const area = (r - l) * (b - t);
    return x >= l && x < r && y >= t && y < b && area < 1_000_000 / 3;
  });
  return hits.length === 1 ? (hits[0] ?? null) : null;
}

/**
 * Normalizes and strictly validates a proposed step against the current screen,
 * privacy rules, and negotiated client capabilities.
 */
export function validateAndGroundStep(
  rawStep: unknown,
  req: StepRequest,
  clientCapabilities: ReadonlySet<string>,
): { valid: true; step: AgentStep } | { valid: false; reason: string } {
  const parsed = AnyStepSchema.safeParse(rawStep);
  if (!parsed.success) {
    return { valid: false, reason: "Step does not match allowed schema" };
  }
  let step = parsed.data;

  // Enforce capability negotiation for extended actions
  if (step.type === "focus" && !clientCapabilities.has("focus")) {
    // Graceful downgrade to click on the editable control if clickable
    const focusNodeId = step.node_id;
    const target = req.controls.find((c) => c.id === focusNodeId && c.click);
    if (!target) return { valid: false, reason: "Client does not support focus capability" };
    step = { type: "click", node_id: target.id };
  }
  if (step.type === "swipe" && !clientCapabilities.has("swipe")) {
    step = { type: "scroll", direction: step.direction };
  }
  if (step.type === "wait" && !clientCapabilities.has("wait")) {
    return { valid: false, reason: "Client does not support wait capability" };
  }

  switch (step.type) {
    case "click": {
      const node = req.controls.find((c) => c.id === step.node_id);
      if (!node || !node.click) {
        return { valid: false, reason: "Click target does not match a visible clickable control" };
      }
      return { valid: true, step };
    }
    case "focus": {
      const node = req.controls.find((c) => c.id === step.node_id);
      if (!node || !node.edit) {
        return { valid: false, reason: "Focus target is not an editable control" };
      }
      return { valid: true, step };
    }
    case "point": {
      const unique = resolveUniquePointControl(req.controls, step.x, step.y);
      if (!unique) {
        return { valid: false, reason: "Point does not uniquely map to one small clickable control" };
      }
      return { valid: true, step };
    }
    case "type": {
      const node = req.controls.find((c) => c.id === step.node_id);
      if (!node || !node.edit) {
        return { valid: false, reason: "Type target is not an editable control" };
      }
      if (containsSensitiveText(step.text)) {
        return { valid: false, reason: "Refused to type sensitive text" };
      }
      return { valid: true, step };
    }
    case "scroll":
    case "swipe":
    case "system":
    case "wait":
      return { valid: true, step };
    case "open": {
      if (containsSensitiveText(step.app)) {
        return { valid: false, reason: "Invalid app name" };
      }
      if (req.allowed_apps && req.allowed_apps.length > 0) {
        const match = req.allowed_apps.find((a) => a.toLowerCase() === step.app.toLowerCase());
        if (!match) {
          return { valid: false, reason: "App is not in client allowed_apps list" };
        }
        return { valid: true, step: { type: "open", app: match } };
      }
      return { valid: true, step };
    }
  }
}

export function extractCapabilities(req: StepRequest, headerValue?: string): Set<string> {
  const caps = new Set<string>(["open_app", "click", "type", "scroll", "back", "verify", "complete", "stop"]);
  if (req.capabilities) {
    for (const c of req.capabilities) caps.add(c.trim().toLowerCase());
  }
  if (headerValue) {
    for (const part of headerValue.split(",")) {
      const clean = part.trim().toLowerCase();
      if (clean) caps.add(clean);
    }
  }
  return caps;
}
