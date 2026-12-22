import type { AgentStep, StepResponse } from "./protocol.js";

export interface StepRecord {
  stepNumber: number;
  phase: "plan" | "verify";
  summary: string;
  stepType?: string;
  verified?: boolean;
  packageName: string;
  screenDigest: string;
  timestampMs: number;
}

export interface EphemeralSession {
  key: string;
  deviceId: string;
  sessionId: string;
  originalGoal: string;
  createdAt: number;
  updatedAt: number;
  lastPackage: string;
  lastScreenDigest: string;
  lastActionSignature: string | null;
  lastStep: AgentStep | null;
  consecutiveUnchangedCount: number;
  recoveryAttempts: number;
  steps: StepRecord[];
  seenRequestIds: Set<string>;
}

interface CachedDecision {
  response: Omit<StepResponse, "id">;
  expiresAt: number;
}

/**
 * Ephemeral in-memory task session & short-lived cache store.
 * Automatically expires idle sessions and NEVER persists raw screenshots or conversations to disk.
 */
export class EphemeralSessionStore {
  private readonly sessions = new Map<string, EphemeralSession>();
  private readonly globalSeenRequestIds = new Map<string, number>();
  private readonly decisionCache = new Map<string, CachedDecision>();

  constructor(
    private readonly ttlMs: number,
    private readonly maxSessions: number,
  ) {}

  private sessionKey(deviceId: string, sessionId: string): string {
    return `${deviceId}::${sessionId}`;
  }

  /**
   * Replay protection: rejects any duplicate request id within the TTL window.
   */
  claimRequestId(deviceId: string, requestId: string, nowMs = Date.now()): boolean {
    this.prune(nowMs);
    const replayKey = `${deviceId}::${requestId}`;
    if (this.globalSeenRequestIds.has(replayKey)) {
      return false;
    }
    this.globalSeenRequestIds.set(replayKey, nowMs + this.ttlMs);
    return true;
  }

  getOrCreate(
    deviceId: string,
    sessionId: string,
    goal: string,
    packageName: string,
    screenDigest: string,
    nowMs = Date.now(),
  ): EphemeralSession {
    this.prune(nowMs);
    const key = this.sessionKey(deviceId, sessionId);
    let existing = this.sessions.get(key);
    if (existing) {
      existing.updatedAt = nowMs;
      // Refresh LRU order
      this.sessions.delete(key);
      this.sessions.set(key, existing);
      return existing;
    }

    if (this.sessions.size >= this.maxSessions) {
      const oldestKey = this.sessions.keys().next().value;
      if (oldestKey) this.sessions.delete(oldestKey);
    }

    existing = {
      key,
      deviceId,
      sessionId,
      originalGoal: goal,
      createdAt: nowMs,
      updatedAt: nowMs,
      lastPackage: packageName,
      lastScreenDigest: screenDigest,
      lastActionSignature: null,
      lastStep: null,
      consecutiveUnchangedCount: 0,
      recoveryAttempts: 0,
      steps: [],
      seenRequestIds: new Set<string>(),
    };
    this.sessions.set(key, existing);
    return existing;
  }

  recordDecision(
    session: EphemeralSession,
    entry: Omit<StepRecord, "stepNumber" | "timestampMs">,
    step: AgentStep | null,
    nowMs = Date.now(),
  ): void {
    const unchanged = session.steps.length > 0 && session.lastScreenDigest === entry.screenDigest;
    session.consecutiveUnchangedCount = unchanged ? session.consecutiveUnchangedCount + 1 : 0;
    session.lastPackage = entry.packageName;
    session.lastScreenDigest = entry.screenDigest;
    session.lastStep = step;
    session.lastActionSignature = step ? `${entry.screenDigest}::${JSON.stringify(step)}` : null;
    session.updatedAt = nowMs;
    session.steps.push({
      ...entry,
      stepNumber: session.steps.length + 1,
      timestampMs: nowMs,
    });
    if (session.steps.length > 16) {
      session.steps.shift();
    }
  }

  isLoopAction(session: EphemeralSession, screenDigest: string, step: AgentStep): boolean {
    const signature = `${screenDigest}::${JSON.stringify(step)}`;
    if (session.lastActionSignature === signature) return true;
    return session.steps.some(
      (s) => s.screenDigest === screenDigest && s.stepType === step.type && s.summary === JSON.stringify(step),
    );
  }

  /**
   * Short-lived read-only cache (8 seconds max) for identical unchanged planning screens
   * on the same device & goal (never caches verify turns or side-effect confirmations).
   */
  getCachedPlan(cacheKey: string, nowMs = Date.now()): Omit<StepResponse, "id"> | null {
    const hit = this.decisionCache.get(cacheKey);
    if (!hit) return null;
    if (hit.expiresAt <= nowMs) {
      this.decisionCache.delete(cacheKey);
      return null;
    }
    return hit.response;
  }

  setCachedPlan(cacheKey: string, response: Omit<StepResponse, "id">, ttlMs = 8_000, nowMs = Date.now()): void {
    if (this.decisionCache.size > 200) {
      const firstKey = this.decisionCache.keys().next().value;
      if (firstKey) this.decisionCache.delete(firstKey);
    }
    this.decisionCache.set(cacheKey, {
      response,
      expiresAt: nowMs + ttlMs,
    });
  }

  clearDeviceSessions(deviceId: string): number {
    let removed = 0;
    for (const [key, sess] of this.sessions.entries()) {
      if (sess.deviceId === deviceId) {
        this.sessions.delete(key);
        removed++;
      }
    }
    return removed;
  }

  activeSessionCount(nowMs = Date.now()): number {
    this.prune(nowMs);
    return this.sessions.size;
  }

  prune(nowMs = Date.now()): void {
    for (const [key, sess] of this.sessions.entries()) {
      if (nowMs - sess.updatedAt > this.ttlMs) {
        this.sessions.delete(key);
      }
    }
    for (const [key, exp] of this.globalSeenRequestIds.entries()) {
      if (exp <= nowMs) {
        this.globalSeenRequestIds.delete(key);
      }
    }
    for (const [key, entry] of this.decisionCache.entries()) {
      if (entry.expiresAt <= nowMs) {
        this.decisionCache.delete(key);
      }
    }
  }
}
