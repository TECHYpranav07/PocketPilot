import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";

export interface PairedDeviceInfo {
  deviceId: string;
  deviceName: string;
  createdAt: number;
  lastSeenAt: number;
  revokedAt: number | null;
  refreshGeneration: number;
}

export interface IssuedTokens {
  deviceId: string;
  accessToken: string;
  accessTokenExpiresIn: number;
  refreshToken: string;
  refreshGeneration: number;
}

export interface VerifiedAccessToken {
  deviceId: string;
  jti: string;
  gen: number;
  iat: number;
  exp: number;
}

interface DeviceRow {
  device_id: string;
  device_name: string;
  refresh_salt: string;
  refresh_hash: string;
  refresh_generation: number;
  created_at: number;
  last_seen_at: number;
  revoked_at: number | null;
}

interface PairingCodeRow {
  code_hash: string;
  device_label: string;
  created_at: number;
  expires_at: number;
  consumed_at: number | null;
}

interface AdminRow {
  key: string;
  value: string;
}

function sha256Hex(value: string): string {
  return crypto.createHash("sha256").update(value).digest("hex");
}

function hashSecretScrypt(secret: string, saltHex?: string): { salt: string; hash: string } {
  const salt = saltHex ?? crypto.randomBytes(16).toString("hex");
  const derived = crypto.scryptSync(secret, salt, 32).toString("hex");
  return { salt, hash: derived };
}

function timingSafeEqualHex(a: string, b: string): boolean {
  const bufA = Buffer.from(a, "hex");
  const bufB = Buffer.from(b, "hex");
  if (bufA.length !== bufB.length || bufA.length === 0) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function base64UrlEncode(input: Buffer | string): string {
  return Buffer.from(input).toString("base64url");
}

function base64UrlDecode(input: string): string {
  return Buffer.from(input, "base64url").toString("utf8");
}

/**
 * Durable zero-cost SQLite store for device pairing, rotating refresh credentials,
 * revocation, and replay protection. Never stores screenshots, OCR text, or goals.
 */
export class AuthStore {
  private readonly db: DatabaseSync;
  private readonly signingSecret: string;

  constructor(
    dbPath: string,
    signingSecret: string,
    private readonly pairingCodeTtlSeconds: number,
    private readonly accessTokenTtlSeconds: number,
  ) {
    if (dbPath !== ":memory:") {
      fs.mkdirSync(path.dirname(dbPath), { recursive: true });
    }
    this.db = new DatabaseSync(dbPath);
    this.signingSecret = signingSecret;
    this.initializeSchema();
  }

  private initializeSchema(): void {
    this.db.exec(`
      PRAGMA journal_mode = WAL;
      PRAGMA foreign_keys = ON;

      CREATE TABLE IF NOT EXISTS pairing_codes (
        code_hash TEXT PRIMARY KEY,
        device_label TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL,
        consumed_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS devices (
        device_id TEXT PRIMARY KEY,
        device_name TEXT NOT NULL,
        refresh_salt TEXT NOT NULL,
        refresh_hash TEXT NOT NULL,
        refresh_generation INTEGER NOT NULL DEFAULT 1,
        created_at INTEGER NOT NULL,
        last_seen_at INTEGER NOT NULL,
        revoked_at INTEGER
      );

      CREATE TABLE IF NOT EXISTS revoked_tokens (
        jti TEXT PRIMARY KEY,
        revoked_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS admin_config (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );
    `);
  }

  close(): void {
    this.db.close();
  }

  isHealthy(): boolean {
    try {
      const row = this.db.prepare("SELECT 1 AS ok").get() as { ok: number } | undefined;
      return row?.ok === 1;
    } catch {
      return false;
    }
  }

  /**
   * Optional first-run admin passphrase bootstrap when PAIRING_ADMIN_SECRET env var is unset.
   * A configured PAIRING_ADMIN_SECRET env var always overrides any claimed fallback hash.
   */
  hasClaimedAdminSecret(): boolean {
    const row = this.db.prepare("SELECT value FROM admin_config WHERE key = ?").get("admin_secret_hash") as
      | AdminRow
      | undefined;
    return Boolean(row?.value);
  }

  claimInitialAdminSecret(passphrase: string): boolean {
    const trimmed = passphrase.trim();
    if (trimmed.length < 12) return false;
    if (this.hasClaimedAdminSecret()) return false;
    const { salt, hash } = hashSecretScrypt(trimmed);
    const result = this.db
      .prepare("INSERT OR IGNORE INTO admin_config (key, value) VALUES (?, ?)")
      .run("admin_secret_hash", `${salt}:${hash}`);
    return Number(result.changes) === 1;
  }

  verifyAdminSecret(candidate: string, envAdminSecret: string): boolean {
    const trimmed = candidate.trim();
    if (!trimmed) return false;
    if (envAdminSecret.length > 0) {
      const expected = sha256Hex(envAdminSecret);
      const actual = sha256Hex(trimmed);
      return timingSafeEqualHex(expected, actual);
    }
    const row = this.db.prepare("SELECT value FROM admin_config WHERE key = ?").get("admin_secret_hash") as
      | AdminRow
      | undefined;
    if (!row?.value) return false;
    const [salt, storedHash] = row.value.split(":");
    if (!salt || !storedHash) return false;
    const computed = hashSecretScrypt(trimmed, salt).hash;
    return timingSafeEqualHex(computed, storedHash);
  }

  /**
   * Generates a single-use pairing code valid for pairingCodeTtlSeconds (default 5 min).
   */
  createPairingCode(deviceLabel = "Android Device", nowMs = Date.now()): {
    code: string;
    expiresAt: number;
    ttlSeconds: number;
  } {
    this.cleanupExpired(nowMs);
    // 10-character uppercase alphanumeric code formatted as XXXXX-XXXXX (~51 bits entropy)
    const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    const bytes = crypto.randomBytes(10);
    let raw = "";
    for (let i = 0; i < 10; i++) {
      raw += alphabet[(bytes[i] ?? 0) % alphabet.length];
    }
    const code = `${raw.slice(0, 5)}-${raw.slice(5)}`;
    const codeHash = sha256Hex(code);
    const expiresAt = nowMs + this.pairingCodeTtlSeconds * 1000;

    this.db
      .prepare(
        "INSERT INTO pairing_codes (code_hash, device_label, created_at, expires_at, consumed_at) VALUES (?, ?, ?, ?, NULL)",
      )
      .run(codeHash, deviceLabel.trim().slice(0, 64) || "Android Device", nowMs, expiresAt);

    return { code, expiresAt, ttlSeconds: this.pairingCodeTtlSeconds };
  }

  /**
   * Atomically consumes a valid single-use pairing code and enrolls the device with
   * a salted scrypt-hashed rotating refresh credential and a 15-minute signed access token.
   */
  pairDevice(pairingCode: string, deviceName = "Android Phone", nowMs = Date.now()): IssuedTokens | null {
    const normalized = pairingCode.trim().toUpperCase();
    if (!normalized) return null;
    const codeHash = sha256Hex(normalized);

    const row = this.db
      .prepare("SELECT code_hash, device_label, created_at, expires_at, consumed_at FROM pairing_codes WHERE code_hash = ?")
      .get(codeHash) as PairingCodeRow | undefined;

    if (!row || row.consumed_at !== null || row.expires_at <= nowMs) {
      return null;
    }

    const consume = this.db
      .prepare("UPDATE pairing_codes SET consumed_at = ? WHERE code_hash = ? AND consumed_at IS NULL AND expires_at > ?")
      .run(nowMs, codeHash, nowMs);

    if (Number(consume.changes) !== 1) {
      return null;
    }

    const deviceId = `dev_${crypto.randomBytes(12).toString("hex")}`;
    const refreshToken = `ppr_${crypto.randomBytes(32).toString("base64url")}`;
    const { salt, hash } = hashSecretScrypt(refreshToken);
    const safeName = deviceName.trim().slice(0, 64) || row.device_label;

    this.db
      .prepare(
        `INSERT INTO devices
         (device_id, device_name, refresh_salt, refresh_hash, refresh_generation, created_at, last_seen_at, revoked_at)
         VALUES (?, ?, ?, ?, 1, ?, ?, NULL)`,
      )
      .run(deviceId, safeName, salt, hash, nowMs, nowMs);

    const accessToken = this.signAccessToken(deviceId, 1, nowMs);
    return {
      deviceId,
      accessToken,
      accessTokenExpiresIn: this.accessTokenTtlSeconds,
      refreshToken,
      refreshGeneration: 1,
    };
  }

  /**
   * Exchanges a valid device_id + refresh_token for a fresh access token AND a newly
   * rotated refresh token. Presenting a previously rotated refresh token revokes the device
   * immediately to defeat credential replay/theft.
   */
  rotateRefreshToken(deviceId: string, refreshToken: string, nowMs = Date.now()): IssuedTokens | null {
    const row = this.db
      .prepare(
        `SELECT device_id, device_name, refresh_salt, refresh_hash, refresh_generation, created_at, last_seen_at, revoked_at
         FROM devices WHERE device_id = ?`,
      )
      .get(deviceId) as DeviceRow | undefined;

    if (!row || row.revoked_at !== null) {
      return null;
    }

    const candidateHash = hashSecretScrypt(refreshToken, row.refresh_salt).hash;
    if (!timingSafeEqualHex(candidateHash, row.refresh_hash)) {
      // Failed refresh check on an existing device with a well-formed prefix signals possible replay; revoke if gen > 1
      if (refreshToken.startsWith("ppr_") && row.refresh_generation > 1) {
        this.revokeDevice(deviceId, nowMs);
      }
      return null;
    }

    const nextGeneration = row.refresh_generation + 1;
    const nextRefresh = `ppr_${crypto.randomBytes(32).toString("base64url")}`;
    const { salt, hash } = hashSecretScrypt(nextRefresh);

    const updated = this.db
      .prepare(
        `UPDATE devices
         SET refresh_salt = ?, refresh_hash = ?, refresh_generation = ?, last_seen_at = ?
         WHERE device_id = ? AND refresh_generation = ? AND revoked_at IS NULL`,
      )
      .run(salt, hash, nextGeneration, nowMs, deviceId, row.refresh_generation);

    if (Number(updated.changes) !== 1) {
      return null;
    }

    const accessToken = this.signAccessToken(deviceId, nextGeneration, nowMs);
    return {
      deviceId,
      accessToken,
      accessTokenExpiresIn: this.accessTokenTtlSeconds,
      refreshToken: nextRefresh,
      refreshGeneration: nextGeneration,
    };
  }

  /**
   * Immediately revokes a paired device in durable SQLite so all active access tokens
   * and refresh credentials fail closed even across server restarts.
   */
  revokeDevice(deviceId: string, nowMs = Date.now()): boolean {
    const res = this.db
      .prepare("UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL")
      .run(nowMs, deviceId);
    return Number(res.changes) > 0;
  }

  revokeAccessToken(jti: string, expiresAtMs: number, nowMs = Date.now()): void {
    this.db
      .prepare("INSERT OR REPLACE INTO revoked_tokens (jti, revoked_at, expires_at) VALUES (?, ?, ?)")
      .run(jti, nowMs, expiresAtMs);
  }

  listDevices(): PairedDeviceInfo[] {
    const rows = this.db
      .prepare(
        "SELECT device_id, device_name, created_at, last_seen_at, revoked_at, refresh_generation FROM devices ORDER BY created_at DESC",
      )
      .all() as Array<{
      device_id: string;
      device_name: string;
      created_at: number;
      last_seen_at: number;
      revoked_at: number | null;
      refresh_generation: number;
    }>;

    return rows.map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      createdAt: r.created_at,
      lastSeenAt: r.last_seen_at,
      revokedAt: r.revoked_at,
      refreshGeneration: r.refresh_generation,
    }));
  }

  signAccessToken(deviceId: string, gen: number, nowMs = Date.now()): string {
    const iat = Math.floor(nowMs / 1000);
    const exp = iat + this.accessTokenTtlSeconds;
    const jti = crypto.randomBytes(12).toString("hex");
    const payload = base64UrlEncode(JSON.stringify({ sub: deviceId, jti, gen, iat, exp }));
    const sig = crypto.createHmac("sha256", this.signingSecret).update(`ppv4.${payload}`).digest("base64url");
    return `ppv4.${payload}.${sig}`;
  }

  verifyAccessToken(token: string, nowMs = Date.now()): VerifiedAccessToken | null {
    const parts = token.trim().split(".");
    if (parts.length !== 3 || parts[0] !== "ppv4") return null;
    const payloadB64 = parts[1] ?? "";
    const sig = parts[2] ?? "";
    if (!payloadB64 || !sig) return null;

    const expectedSig = crypto.createHmac("sha256", this.signingSecret).update(`ppv4.${payloadB64}`).digest("base64url");
    const sigBuf = Buffer.from(sig);
    const expectedBuf = Buffer.from(expectedSig);
    if (sigBuf.length !== expectedBuf.length || !crypto.timingSafeEqual(sigBuf, expectedBuf)) {
      return null;
    }

    let parsed: { sub?: string; jti?: string; gen?: number; iat?: number; exp?: number };
    try {
      parsed = JSON.parse(base64UrlDecode(payloadB64)) as typeof parsed;
    } catch {
      return null;
    }

    if (
      typeof parsed.sub !== "string" ||
      typeof parsed.jti !== "string" ||
      typeof parsed.gen !== "number" ||
      typeof parsed.iat !== "number" ||
      typeof parsed.exp !== "number"
    ) {
      return null;
    }

    const nowSec = Math.floor(nowMs / 1000);
    if (parsed.exp <= nowSec) {
      return null;
    }

    // Check durable revocation in SQLite
    const device = this.db
      .prepare("SELECT revoked_at FROM devices WHERE device_id = ?")
      .get(parsed.sub) as { revoked_at: number | null } | undefined;

    if (!device || device.revoked_at !== null) {
      return null;
    }

    const revokedTok = this.db
      .prepare("SELECT jti FROM revoked_tokens WHERE jti = ?")
      .get(parsed.jti) as { jti: string } | undefined;

    if (revokedTok) {
      return null;
    }

    this.db.prepare("UPDATE devices SET last_seen_at = ? WHERE device_id = ?").run(nowMs, parsed.sub);

    return {
      deviceId: parsed.sub,
      jti: parsed.jti,
      gen: parsed.gen,
      iat: parsed.iat,
      exp: parsed.exp,
    };
  }

  cleanupExpired(nowMs = Date.now()): void {
    this.db.prepare("DELETE FROM pairing_codes WHERE expires_at <= ? OR consumed_at IS NOT NULL").run(nowMs);
    this.db.prepare("DELETE FROM revoked_tokens WHERE expires_at <= ?").run(nowMs);
  }
}
