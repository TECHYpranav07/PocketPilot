import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { after, before, describe, it } from "node:test";
import { createBackendApp, type CreatedBackend } from "../src/app.js";
import { AuthStore } from "../src/authStore.js";
import { loadConfig } from "../src/config.js";

async function startServer(backend: CreatedBackend): Promise<{ url: string; close: () => Promise<void> }> {
  const server = http.createServer(backend.app);
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  assert(addr && typeof addr === "object");
  return {
    url: `http://127.0.0.1:${addr.port}`,
    close: () =>
      new Promise<void>((resolve) => {
        server.close(() => {
          backend.close();
          resolve();
        });
      }),
  };
}

describe("PocketPilot 4.0 AuthStore & Device Pairing Lifecycle", () => {
  const adminSecret = "test-admin-secret-minimum-length";
  const signingSecret = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  it("enforces single-use pairing codes, 5-min expiry, rotating refresh tokens, and token revocation", () => {
    const store = new AuthStore(":memory:", signingSecret, 300, 900);
    const t0 = 1_700_000_000_000;

    // 1. Expired pairing code must fail
    const expiredCode = store.createPairingCode("Galaxy M52", t0);
    assert.equal(store.pairDevice(expiredCode.code, "Galaxy M52", t0 + 301_000), null);

    // 2. Valid pairing code succeeds exactly once
    const validCode = store.createPairingCode("Galaxy M52", t0);
    const paired = store.pairDevice(validCode.code, "Galaxy M52", t0 + 5_000);
    assert(paired !== null);
    assert.equal(paired.refreshGeneration, 1);

    // Reusing the same single-use code must fail
    assert.equal(store.pairDevice(validCode.code, "Attacker Phone", t0 + 6_000), null);

    // 3. Access token is valid within 15 minutes and rejected after expiry
    const okNow = store.verifyAccessToken(paired.accessToken, t0 + 10_000);
    assert.equal(okNow?.deviceId, paired.deviceId);
    const expiredTok = store.verifyAccessToken(paired.accessToken, t0 + 910_000);
    assert.equal(expiredTok, null);

    // 4. Refresh rotation issues gen=2 and invalidates gen=1
    const rotated = store.rotateRefreshToken(paired.deviceId, paired.refreshToken, t0 + 60_000);
    assert(rotated !== null);
    assert.equal(rotated.refreshGeneration, 2);
    assert.notEqual(rotated.refreshToken, paired.refreshToken);

    // 5. Replaying already-rotated gen=1 refresh token fails AND revokes the device!
    assert.equal(store.rotateRefreshToken(paired.deviceId, paired.refreshToken, t0 + 65_000), null);
    assert.equal(store.verifyAccessToken(rotated.accessToken, t0 + 66_000), null);

    store.close();
  });

  it("persists paired devices, refresh generations, and revocations across server restarts (SQLite durability)", () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "pp-auth-"));
    const dbPath = path.join(tmpDir, "auth.sqlite");
    const t0 = 1_700_000_000_000;

    try {
      // Boot #1: pair device and rotate refresh token
      const store1 = new AuthStore(dbPath, signingSecret, 300, 900);
      const code = store1.createPairingCode("Galaxy M52", t0);
      const paired = store1.pairDevice(code.code, "Galaxy M52", t0 + 1_000);
      assert(paired !== null);
      const rotated = store1.rotateRefreshToken(paired.deviceId, paired.refreshToken, t0 + 10_000);
      assert(rotated !== null);
      store1.close();

      // Boot #2 (simulated server restart with same SQLite DB & signing secret)
      const store2 = new AuthStore(dbPath, signingSecret, 300, 900);
      assert.equal(store2.verifyAccessToken(rotated.accessToken, t0 + 20_000)?.deviceId, paired.deviceId);
      const rotated2 = store2.rotateRefreshToken(paired.deviceId, rotated.refreshToken, t0 + 25_000);
      assert(rotated2 !== null);
      assert.equal(rotated2.refreshGeneration, 3);

      // Revoke and restart again
      assert.equal(store2.revokeDevice(paired.deviceId, t0 + 30_000), true);
      store2.close();

      // Boot #3: revoked device remains revoked after restart
      const store3 = new AuthStore(dbPath, signingSecret, 300, 900);
      assert.equal(store3.verifyAccessToken(rotated2.accessToken, t0 + 35_000), null);
      assert.equal(store3.rotateRefreshToken(paired.deviceId, rotated2.refreshToken, t0 + 35_000), null);
      store3.close();
    } finally {
      fs.rmSync(tmpDir, { recursive: true, force: true });
    }
  });

  describe("HTTP Authentication Endpoints", () => {
    let url = "";
    let closeServer: (() => Promise<void>) | null = null;

    before(async () => {
      const config = loadConfig({
        NODE_ENV: "test",
        AUTH_DB_PATH: ":memory:",
        PAIRING_ADMIN_SECRET: adminSecret,
        TOKEN_SIGNING_SECRET: signingSecret,
        REASONING_PROVIDER: "mock",
      });
      const backend = createBackendApp({ config });
      const started = await startServer(backend);
      url = started.url;
      closeServer = started.close;
    });

    after(async () => {
      if (closeServer) await closeServer();
    });

    it("rejects unauthenticated /step and /auth/pair-code requests", async () => {
      const stepRes = await fetch(`${url}/step`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({}),
      });
      assert.equal(stepRes.status, 401);

      const pairCodeRes = await fetch(`${url}/auth/pair-code`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Admin-Secret": "wrong-secret" },
        body: JSON.stringify({}),
      });
      assert.equal(pairCodeRes.status, 401);
    });

    it("completes full HTTP pair-code -> pair -> refresh -> revoke flow", async () => {
      const codeRes = await fetch(`${url}/auth/pair-code`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Admin-Secret": adminSecret },
        body: JSON.stringify({ device_label: "Galaxy M52" }),
      });
      assert.equal(codeRes.status, 201);
      const codeBody = (await codeRes.json()) as { pairing_code: string; expires_in: number };
      assert.match(codeBody.pairing_code, /^[A-Z2-9]{5}-[A-Z2-9]{5}$/);
      assert.equal(codeBody.expires_in, 300);

      const pairRes = await fetch(`${url}/auth/pair`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ pairing_code: codeBody.pairing_code, device_name: "Samsung M52" }),
      });
      assert.equal(pairRes.status, 200);
      const pairBody = (await pairRes.json()) as {
        device_id: string;
        access_token: string;
        refresh_token: string;
        refresh_generation: number;
      };
      assert(pairBody.device_id.startsWith("dev_"));
      assert(pairBody.access_token.startsWith("ppv4."));
      assert.equal(pairBody.refresh_generation, 1);

      // Refresh token rotation
      const refreshRes = await fetch(`${url}/auth/token`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ device_id: pairBody.device_id, refresh_token: pairBody.refresh_token }),
      });
      assert.equal(refreshRes.status, 200);
      const refreshBody = (await refreshRes.json()) as {
        access_token: string;
        refresh_token: string;
        refresh_generation: number;
      };
      assert.equal(refreshBody.refresh_generation, 2);

      // Revoke using Bearer token
      const revokeRes = await fetch(`${url}/auth/revoke`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${refreshBody.access_token}`,
        },
        body: JSON.stringify({}),
      });
      assert.equal(revokeRes.status, 200);

      // Metrics endpoint now rejects revoked token
      const metricsRes = await fetch(`${url}/metrics`, {
        headers: { Authorization: `Bearer ${refreshBody.access_token}` },
      });
      assert.equal(metricsRes.status, 401);
    });
  });
});
