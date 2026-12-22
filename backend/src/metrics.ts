export interface MetricSummary {
  count: number;
  p50_ms: number;
  p95_ms: number;
  min_ms: number;
  max_ms: number;
  small_sample: boolean;
}

export interface TelemetryReport {
  uptime_ms: number;
  cold_start_ms: number | null;
  requests_total: number;
  requests_succeeded: number;
  requests_failed: number;
  success_rate: number;
  failure_rate: number;
  cache_hits: number;
  metrics: Record<string, MetricSummary>;
}

const MAX_SAMPLES_PER_METRIC = 500;

export class MetricsTracker {
  private readonly startedAt = Date.now();
  private readonly samples = new Map<string, number[]>();
  private coldStartMs: number | null = null;
  private requestsTotal = 0;
  private requestsSucceeded = 0;
  private requestsFailed = 0;
  private cacheHits = 0;

  record(metric: string, ms: number): void {
    if (!Number.isFinite(ms) || ms < 0) return;
    let list = this.samples.get(metric);
    if (!list) {
      list = [];
      this.samples.set(metric, list);
    }
    if (list.length >= MAX_SAMPLES_PER_METRIC) {
      list.shift();
    }
    list.push(Math.round(ms));
  }

  recordColdStart(ms: number): void {
    if (this.coldStartMs === null && Number.isFinite(ms) && ms >= 0) {
      this.coldStartMs = Math.round(ms);
    }
  }

  recordOutcome(succeeded: boolean, cacheHit = false): void {
    this.requestsTotal++;
    if (succeeded) this.requestsSucceeded++;
    else this.requestsFailed++;
    if (cacheHit) this.cacheHits++;
  }

  summarizeMetric(values: number[]): MetricSummary {
    const sorted = [...values].sort((a, b) => a - b);
    const n = sorted.length;
    const p50Idx = Math.max(0, Math.ceil(0.5 * n) - 1);
    const p95Idx = Math.max(0, Math.ceil(0.95 * n) - 1);
    return {
      count: n,
      p50_ms: sorted[p50Idx] ?? 0,
      p95_ms: sorted[p95Idx] ?? 0,
      min_ms: sorted[0] ?? 0,
      max_ms: sorted[n - 1] ?? 0,
      small_sample: n < 20,
    };
  }

  report(): TelemetryReport {
    const metrics: Record<string, MetricSummary> = {};
    for (const [key, list] of this.samples.entries()) {
      if (list.length > 0) {
        metrics[key] = this.summarizeMetric(list);
      }
    }
    const total = this.requestsTotal;
    return {
      uptime_ms: Date.now() - this.startedAt,
      cold_start_ms: this.coldStartMs,
      requests_total: total,
      requests_succeeded: this.requestsSucceeded,
      requests_failed: this.requestsFailed,
      success_rate: total > 0 ? Number((this.requestsSucceeded / total).toFixed(4)) : 0,
      failure_rate: total > 0 ? Number((this.requestsFailed / total).toFixed(4)) : 0,
      cache_hits: this.cacheHits,
      metrics,
    };
  }
}
