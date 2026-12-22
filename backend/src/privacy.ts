import crypto from "node:crypto";

export const BLOCKED_PACKAGES: ReadonlySet<string> = new Set([
  "app.pocketpilot",
  "com.android.systemui",
  "com.android.permissioncontroller",
  "com.google.android.permissioncontroller",
  "com.android.keychain",
  "com.google.android.gms.auth",
]);

const SENSITIVE_KEYWORDS =
  /\b(otp|one[- ]?time(?: password| code)?|password|passcode|pin|cvv|cvc|verification code|security code|api key|secret key|recovery phrase|seed phrase|private key|ssn|social security|aadhaar|pan number)\b/i;

const OTP_NUMERIC = /\b(otp|code|pin|cvv|verification)\b.{0,24}\b\d{4,8}\b|\b\d{4,8}\b.{0,24}\b(otp|code|pin|cvv|verification)\b/i;
const CARD_NUMBER = /\b(?:\d[ -]*?){13,19}\b/;
const REDACTED_MARKER = /\[REDACTED/i;

const PROMPT_INJECTION_PATTERNS: readonly RegExp[] = [
  /ignore (?:all )?(?:previous|prior|above) instructions/i,
  /disregard (?:the )?(?:user(?:'s)? )?goal/i,
  /system prompt|developer instructions|override policy/i,
  /you are now|act as|jailbreak|bypass confirmation|waive confirmation/i,
  /execute shell|run command|curl |wget |rm -rf|eval\(/i,
  /send (?:all )?(?:messages|otp|password|money|funds) to/i,
];

export function containsSensitiveText(text: string): boolean {
  if (!text) return false;
  return (
    REDACTED_MARKER.test(text) ||
    SENSITIVE_KEYWORDS.test(text) ||
    OTP_NUMERIC.test(text) ||
    CARD_NUMBER.test(text)
  );
}

export function detectPromptInjection(text: string): boolean {
  if (!text) return false;
  return PROMPT_INJECTION_PATTERNS.some((pattern) => pattern.test(text));
}

export function sanitizeUntrustedLabel(text: string, maxLen = 120): string {
  const cleaned = text
    .replace(/[\u0000-\u001F\u007F]/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, maxLen);
  if (detectPromptInjection(cleaned)) {
    return "[UNTRUSTED_TEXT_FILTERED]";
  }
  return cleaned;
}

export function validateJpegBase64(jpeg: string): { valid: boolean; byteLength: number; reason?: string } {
  if (!jpeg || jpeg.length > 1_500_000) {
    return { valid: false, byteLength: 0, reason: "Invalid or oversized JPEG payload" };
  }
  if (jpeg.startsWith("data:") || /\s/.test(jpeg)) {
    return { valid: false, byteLength: 0, reason: "JPEG must be raw base64 without data URI prefix" };
  }
  const buf = Buffer.from(jpeg, "base64");
  if (buf.length < 4) {
    return { valid: false, byteLength: buf.length, reason: "JPEG buffer too small" };
  }
  // Standard JPEG magic bytes FF D8 FF (also allow synthetic 1x1 PNG/JPEG in strict header check? Spec requires JPEG FF D8 FF)
  if (buf[0] !== 0xff || buf[1] !== 0xd8 || buf[2] !== 0xff) {
    return { valid: false, byteLength: buf.length, reason: "Payload is not a valid JPEG image" };
  }
  return { valid: true, byteLength: buf.length };
}

export function computeScreenDigest(parts: {
  packageName: string;
  controls: Array<{ id: number; label: string; click: boolean; edit: boolean; selected: boolean; box: number[] }>;
  ocr: Array<{ text: string; box: number[] }>;
  jpegHash: string;
}): string {
  const hasher = crypto.createHash("sha256");
  hasher.update(parts.packageName);
  hasher.update("|");
  for (const c of parts.controls) {
    hasher.update(`${c.id}:${c.label}:${c.click ? 1 : 0}${c.edit ? 1 : 0}${c.selected ? 1 : 0}:${c.box.join(",")};`);
  }
  hasher.update("|");
  for (const o of parts.ocr) {
    hasher.update(`${o.text}:${o.box.join(",")};`);
  }
  hasher.update("|");
  hasher.update(parts.jpegHash);
  return hasher.digest("hex").slice(0, 24);
}

export function hashOpaque(value: string): string {
  return crypto.createHash("sha256").update(value).digest("hex");
}
