import {
  formatUtcDate,
  type DurableObjectNamespaceLike,
  type DurableObjectStateLike,
  type DurableObjectStorageLike,
  type SqlStorageLike
} from "./user-quota-do.ts";

export type CircuitState = "closed" | "open" | "half_open";

export const PROVIDER_CIRCUIT_DO_NAME = "exa-tavily-global-v1";
export const DEFAULT_GLOBAL_FAILURE_THRESHOLD = 2;
export const DEFAULT_GLOBAL_COOLDOWN_MS = 60_000;
export const DEFAULT_GLOBAL_MAX_FALLBACK_IN_FLIGHT = 2;
export const DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET = 25;
export const DEFAULT_PROBE_LEASE_TTL_MS = 35_000;
export const DEFAULT_FALLBACK_LEASE_TTL_MS = 35_000;
export const DEFAULT_BUDGET_RETENTION_DAYS = 7;

const MAX_REASONABLE_NOW_MS = 4_102_444_800_000; // 2100-01-01T00:00:00Z
const SAFE_LEASE_ID_REGEX = /^[A-Za-z0-9_-]{8,128}$/;

export interface GlobalCircuitConfig {
  readonly failureThreshold: number;
  readonly cooldownMs: number;
  readonly maxFallbackInFlight: number;
  readonly dailyFallbackBudget: number;
  readonly probeLeaseTtlMs: number;
  readonly fallbackLeaseTtlMs: number;
}

export interface AcquireProbeRequest {
  readonly nowMs: number;
  readonly cooldownMs: number;
  readonly probeLeaseTtlMs: number;
}

export interface ReportProbeSuccessRequest {
  readonly epoch: number;
  readonly probeLeaseId: string;
  readonly nowMs: number;
}

export interface ReleaseAmbiguousProbeRequest {
  readonly epoch: number;
  readonly probeLeaseId: string;
  readonly nowMs: number;
  readonly cooldownMs: number;
}

export interface RecordFailureRequest {
  readonly nowMs: number;
  readonly isProbe: boolean;
  readonly epoch: number;
  readonly probeLeaseId?: string | null;
  readonly failureThreshold: number;
  readonly cooldownMs: number;
  readonly maxFallbackInFlight: number;
  readonly dailyFallbackBudget: number;
  readonly fallbackLeaseTtlMs: number;
  readonly probeLeaseTtlMs: number;
}

export interface ReleaseFallbackLeaseRequest {
  readonly leaseId: string;
}

export interface AcquireDirectFallbackLeaseRequest {
  readonly nowMs: number;
  readonly maxFallbackInFlight: number;
  readonly dailyFallbackBudget: number;
  readonly fallbackLeaseTtlMs: number;
}

export interface GlobalCircuitSnapshot {
  readonly state: CircuitState;
  readonly epoch: number;
  readonly openUntilMs: number;
  readonly consecutiveFailures: number;
  readonly probeLeaseExpiresAtMs: number;
}

export type AcquireProbeResult =
  | {
      readonly ok: true;
      readonly granted: true;
      readonly isProbe: boolean;
      readonly snapshot: GlobalCircuitSnapshot;
      readonly probeLeaseId: string | null;
    }
  | {
      readonly ok: true;
      readonly granted: false;
      readonly snapshot: GlobalCircuitSnapshot;
      readonly retryAfterSeconds: string;
    }
  | { readonly ok: false; readonly status: 400 | 503; readonly error: string };

export type RecordFailureResult =
  | {
      readonly ok: true;
      readonly allowFallback: boolean;
      readonly fallbackLeaseId: string | null;
      readonly denyReason:
        | "none"
        | "circuit_open"
        | "stale_epoch"
        | "half_open_busy"
        | "concurrency_limit"
        | "budget_exhausted";
      readonly retryAfterSeconds: string | null;
      readonly remainingDailyBudget: number;
      readonly snapshot: GlobalCircuitSnapshot;
    }
  | { readonly ok: false; readonly status: 400 | 503; readonly error: string };

export type SimpleCircuitOpResult =
  | { readonly ok: true; readonly snapshot: GlobalCircuitSnapshot }
  | { readonly ok: false; readonly status: 400 | 503; readonly error: string };

export type DirectFallbackLeaseResult =
  | {
      readonly ok: true;
      readonly allowFallback: boolean;
      readonly fallbackLeaseId: string | null;
      readonly denyReason: "none" | "concurrency_limit" | "budget_exhausted";
      readonly retryAfterSeconds: string | null;
      readonly remainingDailyBudget: number;
    }
  | { readonly ok: false; readonly status: 400 | 503; readonly error: string };

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isValidNowMs(value: unknown): value is number {
  return (
    typeof value === "number" &&
    Number.isSafeInteger(value) &&
    value > 0 &&
    value < MAX_REASONABLE_NOW_MS
  );
}

function isValidEpoch(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}

function isValidIntRange(value: unknown, min: number, max: number): value is number {
  return (
    typeof value === "number" &&
    Number.isSafeInteger(value) &&
    value >= min &&
    value <= max
  );
}

function isValidCircuitState(value: unknown): value is CircuitState {
  return value === "closed" || value === "open" || value === "half_open";
}

function isValidLeaseId(value: unknown): value is string {
  return typeof value === "string" && SAFE_LEASE_ID_REGEX.test(value);
}

function generateLeaseId(prefix: string): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  let hex = "";
  for (const byte of bytes) {
    hex += byte.toString(16).padStart(2, "0");
  }
  return `${prefix}_${hex}`;
}

export function resolveGlobalCircuitConfig(
  env?: {
    readonly DAILY_TAVILY_FALLBACK_BUDGET?: string;
    readonly TAVILY_MAX_FALLBACK_IN_FLIGHT?: string;
    readonly EXA_CIRCUIT_FAILURE_THRESHOLD?: string;
    readonly EXA_CIRCUIT_COOLDOWN_MS?: string;
  },
  overrides?: Partial<GlobalCircuitConfig>
): GlobalCircuitConfig {
  function parseIntRange(
    raw: string | undefined,
    min: number,
    max: number,
    fallback: number
  ): number {
    if (!raw || !/^\d+$/.test(raw.trim())) {
      return fallback;
    }
    const parsed = Number.parseInt(raw.trim(), 10);
    return isValidIntRange(parsed, min, max) ? parsed : fallback;
  }

  const failureThreshold =
    overrides?.failureThreshold !== undefined &&
    isValidIntRange(overrides.failureThreshold, 1, 20)
      ? overrides.failureThreshold
      : parseIntRange(
          env?.EXA_CIRCUIT_FAILURE_THRESHOLD,
          1,
          20,
          DEFAULT_GLOBAL_FAILURE_THRESHOLD
        );

  const cooldownMs =
    overrides?.cooldownMs !== undefined &&
    isValidIntRange(overrides.cooldownMs, 1_000, 300_000)
      ? overrides.cooldownMs
      : parseIntRange(
          env?.EXA_CIRCUIT_COOLDOWN_MS,
          1_000,
          300_000,
          DEFAULT_GLOBAL_COOLDOWN_MS
        );

  const maxFallbackInFlight =
    overrides?.maxFallbackInFlight !== undefined &&
    isValidIntRange(overrides.maxFallbackInFlight, 1, 20)
      ? overrides.maxFallbackInFlight
      : parseIntRange(
          env?.TAVILY_MAX_FALLBACK_IN_FLIGHT,
          1,
          20,
          DEFAULT_GLOBAL_MAX_FALLBACK_IN_FLIGHT
        );

  const dailyFallbackBudget =
    overrides?.dailyFallbackBudget !== undefined &&
    isValidIntRange(overrides.dailyFallbackBudget, 0, 10_000)
      ? overrides.dailyFallbackBudget
      : parseIntRange(
          env?.DAILY_TAVILY_FALLBACK_BUDGET,
          0,
          10_000,
          DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET
        );

  const probeLeaseTtlMs =
    overrides?.probeLeaseTtlMs !== undefined &&
    isValidIntRange(overrides.probeLeaseTtlMs, 1_000, 60_000)
      ? overrides.probeLeaseTtlMs
      : DEFAULT_PROBE_LEASE_TTL_MS;

  const fallbackLeaseTtlMs =
    overrides?.fallbackLeaseTtlMs !== undefined &&
    isValidIntRange(overrides.fallbackLeaseTtlMs, 1_000, 60_000)
      ? overrides.fallbackLeaseTtlMs
      : DEFAULT_FALLBACK_LEASE_TTL_MS;

  return {
    failureThreshold,
    cooldownMs,
    maxFallbackInFlight,
    dailyFallbackBudget,
    probeLeaseTtlMs,
    fallbackLeaseTtlMs
  };
}

function initProviderCircuitSchema(sql: SqlStorageLike): void {
  sql.exec(`
    CREATE TABLE IF NOT EXISTS circuit_state (
      id INTEGER PRIMARY KEY CHECK (id = 1),
      state TEXT NOT NULL,
      epoch INTEGER NOT NULL DEFAULT 0,
      consecutive_failures INTEGER NOT NULL DEFAULT 0,
      open_until_ms INTEGER NOT NULL DEFAULT 0,
      probe_lease_id TEXT,
      probe_lease_expires_at_ms INTEGER NOT NULL DEFAULT 0,
      updated_at_ms INTEGER NOT NULL DEFAULT 0
    )
  `);
  sql.exec(`
    CREATE TABLE IF NOT EXISTS fallback_leases (
      lease_id TEXT PRIMARY KEY,
      expires_at_ms INTEGER NOT NULL
    )
  `);
  sql.exec(`
    CREATE INDEX IF NOT EXISTS idx_fallback_leases_expires
      ON fallback_leases(expires_at_ms)
  `);
  sql.exec(`
    CREATE TABLE IF NOT EXISTS fallback_daily_budget (
      utc_date TEXT PRIMARY KEY,
      used_count INTEGER NOT NULL DEFAULT 0,
      updated_at_ms INTEGER NOT NULL
    )
  `);
}

interface RawCircuitRow {
  readonly state: CircuitState;
  readonly epoch: number;
  readonly consecutive_failures: number;
  readonly open_until_ms: number;
  readonly probe_lease_id: string | null;
  readonly probe_lease_expires_at_ms: number;
}

function loadOrInitCircuitRow(sql: SqlStorageLike, nowMs: number): RawCircuitRow {
  sql.exec(
    `INSERT OR IGNORE INTO circuit_state (
       id, state, epoch, consecutive_failures, open_until_ms,
       probe_lease_id, probe_lease_expires_at_ms, updated_at_ms
     ) VALUES (1, 'closed', 0, 0, 0, NULL, 0, ?)`,
    nowMs
  );
  const rows = sql
    .exec(
      `SELECT state, epoch, consecutive_failures, open_until_ms,
              probe_lease_id, probe_lease_expires_at_ms
       FROM circuit_state WHERE id = 1`
    )
    .toArray();
  const row = rows[0];
  if (
    !row ||
    !isValidCircuitState(row.state) ||
    typeof row.epoch !== "number" ||
    !Number.isSafeInteger(row.epoch) ||
    typeof row.consecutive_failures !== "number" ||
    !Number.isSafeInteger(row.consecutive_failures) ||
    typeof row.open_until_ms !== "number" ||
    !Number.isSafeInteger(row.open_until_ms) ||
    typeof row.probe_lease_expires_at_ms !== "number" ||
    !Number.isSafeInteger(row.probe_lease_expires_at_ms)
  ) {
    throw new Error("corrupt_circuit_state");
  }
  return {
    state: row.state,
    epoch: row.epoch,
    consecutive_failures: row.consecutive_failures,
    open_until_ms: row.open_until_ms,
    probe_lease_id: typeof row.probe_lease_id === "string" ? row.probe_lease_id : null,
    probe_lease_expires_at_ms: row.probe_lease_expires_at_ms
  };
}

function toSnapshot(row: RawCircuitRow): GlobalCircuitSnapshot {
  return {
    state: row.state,
    epoch: row.epoch,
    openUntilMs: row.open_until_ms,
    consecutiveFailures: row.consecutive_failures,
    probeLeaseExpiresAtMs: row.probe_lease_expires_at_ms
  };
}

function expireStaleProbeIfNeeded(
  sql: SqlStorageLike,
  row: RawCircuitRow,
  nowMs: number
): RawCircuitRow {
  if (row.state !== "half_open" || nowMs < row.probe_lease_expires_at_ms) {
    return row;
  }
  const nextEpoch = row.epoch + 1;
  sql.exec(
    `UPDATE circuit_state
     SET state = 'open',
         epoch = ?,
         open_until_ms = ?,
         probe_lease_id = NULL,
         probe_lease_expires_at_ms = 0,
         updated_at_ms = ?
     WHERE id = 1`,
    nextEpoch,
    nowMs,
    nowMs
  );
  return {
    ...row,
    state: "open",
    epoch: nextEpoch,
    open_until_ms: nowMs,
    probe_lease_id: null,
    probe_lease_expires_at_ms: 0
  };
}

function validateAcquireProbeRequest(raw: unknown): AcquireProbeRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidNowMs(raw.nowMs)) return null;
  if (!isValidIntRange(raw.cooldownMs, 1_000, 300_000)) return null;
  if (!isValidIntRange(raw.probeLeaseTtlMs, 1_000, 60_000)) return null;
  return {
    nowMs: raw.nowMs,
    cooldownMs: raw.cooldownMs,
    probeLeaseTtlMs: raw.probeLeaseTtlMs
  };
}

function validateReportProbeSuccessRequest(
  raw: unknown
): ReportProbeSuccessRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidEpoch(raw.epoch)) return null;
  if (!isValidLeaseId(raw.probeLeaseId)) return null;
  if (!isValidNowMs(raw.nowMs)) return null;
  return {
    epoch: raw.epoch,
    probeLeaseId: raw.probeLeaseId,
    nowMs: raw.nowMs
  };
}

function validateReleaseAmbiguousProbeRequest(
  raw: unknown
): ReleaseAmbiguousProbeRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidEpoch(raw.epoch)) return null;
  if (!isValidLeaseId(raw.probeLeaseId)) return null;
  if (!isValidNowMs(raw.nowMs)) return null;
  if (!isValidIntRange(raw.cooldownMs, 1_000, 300_000)) return null;
  return {
    epoch: raw.epoch,
    probeLeaseId: raw.probeLeaseId,
    nowMs: raw.nowMs,
    cooldownMs: raw.cooldownMs
  };
}

function validateRecordFailureRequest(raw: unknown): RecordFailureRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidNowMs(raw.nowMs)) return null;
  if (typeof raw.isProbe !== "boolean") return null;
  if (!isValidEpoch(raw.epoch)) return null;
  if (
    raw.probeLeaseId !== undefined &&
    raw.probeLeaseId !== null &&
    !isValidLeaseId(raw.probeLeaseId)
  ) {
    return null;
  }
  if (!isValidIntRange(raw.failureThreshold, 1, 20)) return null;
  if (!isValidIntRange(raw.cooldownMs, 1_000, 300_000)) return null;
  if (!isValidIntRange(raw.maxFallbackInFlight, 1, 20)) return null;
  if (!isValidIntRange(raw.dailyFallbackBudget, 0, 10_000)) return null;
  if (!isValidIntRange(raw.fallbackLeaseTtlMs, 1_000, 60_000)) return null;
  if (!isValidIntRange(raw.probeLeaseTtlMs, 1_000, 60_000)) return null;
  return {
    nowMs: raw.nowMs,
    isProbe: raw.isProbe,
    epoch: raw.epoch,
    probeLeaseId:
      typeof raw.probeLeaseId === "string" ? raw.probeLeaseId : null,
    failureThreshold: raw.failureThreshold,
    cooldownMs: raw.cooldownMs,
    maxFallbackInFlight: raw.maxFallbackInFlight,
    dailyFallbackBudget: raw.dailyFallbackBudget,
    fallbackLeaseTtlMs: raw.fallbackLeaseTtlMs,
    probeLeaseTtlMs: raw.probeLeaseTtlMs
  };
}

function validateReleaseFallbackLeaseRequest(
  raw: unknown
): ReleaseFallbackLeaseRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidLeaseId(raw.leaseId)) return null;
  return { leaseId: raw.leaseId };
}

function validateAcquireDirectFallbackLeaseRequest(
  raw: unknown
): AcquireDirectFallbackLeaseRequest | null {
  if (!isPlainRecord(raw)) return null;
  if (!isValidNowMs(raw.nowMs)) return null;
  if (!isValidIntRange(raw.maxFallbackInFlight, 1, 20)) return null;
  if (!isValidIntRange(raw.dailyFallbackBudget, 0, 10_000)) return null;
  if (!isValidIntRange(raw.fallbackLeaseTtlMs, 1_000, 60_000)) return null;
  return {
    nowMs: raw.nowMs,
    maxFallbackInFlight: raw.maxFallbackInFlight,
    dailyFallbackBudget: raw.dailyFallbackBudget,
    fallbackLeaseTtlMs: raw.fallbackLeaseTtlMs
  };
}

/**
 * SQLite-backed singleton Durable Object coordinating global Exa circuit state
 * (`closed` / `open` / `half_open`), single global half-open probe leases,
 * global concurrent Tavily fallback slots, and UTC-day Tavily fallback budgets.
 */
export class ProviderCircuitDO {
  private readonly storage: DurableObjectStorageLike;
  private schemaInitialized = false;

  constructor(ctx: DurableObjectStateLike) {
    this.storage = ctx.storage;
  }

  private runInTx<T>(fn: (sql: SqlStorageLike) => T): T {
    const shouldInitSchema = !this.schemaInitialized;
    const result = this.storage.transactionSync(() => {
      if (shouldInitSchema) {
        initProviderCircuitSchema(this.storage.sql);
      }
      return fn(this.storage.sql);
    });
    if (shouldInitSchema) {
      this.schemaInitialized = true;
    }
    return result;
  }

  acquireProbe(rawReq: AcquireProbeRequest): AcquireProbeResult {
    const req = validateAcquireProbeRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    try {
      return this.runInTx((sql) => {
        let row = loadOrInitCircuitRow(sql, req.nowMs);
        row = expireStaleProbeIfNeeded(sql, row, req.nowMs);

        if (row.state === "closed") {
          return {
            ok: true,
            granted: true,
            isProbe: false,
            snapshot: toSnapshot(row),
            probeLeaseId: null
          };
        }

        if (row.state === "half_open") {
          return {
            ok: true,
            granted: false,
            snapshot: toSnapshot(row),
            retryAfterSeconds: "5"
          };
        }

        if (req.nowMs < row.open_until_ms) {
          const retryAfter = Math.max(
            1,
            Math.ceil((row.open_until_ms - req.nowMs) / 1000)
          );
          return {
            ok: true,
            granted: false,
            snapshot: toSnapshot(row),
            retryAfterSeconds: String(retryAfter)
          };
        }

        const nextEpoch = row.epoch + 1;
        const probeLeaseId = generateLeaseId("prb");
        const leaseExpiry = req.nowMs + req.probeLeaseTtlMs;
        sql.exec(
          `UPDATE circuit_state
           SET state = 'half_open',
               epoch = ?,
               probe_lease_id = ?,
               probe_lease_expires_at_ms = ?,
               updated_at_ms = ?
           WHERE id = 1`,
          nextEpoch,
          probeLeaseId,
          leaseExpiry,
          req.nowMs
        );

        return {
          ok: true,
          granted: true,
          isProbe: true,
          snapshot: {
            state: "half_open",
            epoch: nextEpoch,
            openUntilMs: row.open_until_ms,
            consecutiveFailures: row.consecutive_failures,
            probeLeaseExpiresAtMs: leaseExpiry
          },
          probeLeaseId
        };
      });
    } catch {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
  }

  reportProbeSuccess(rawReq: ReportProbeSuccessRequest): SimpleCircuitOpResult {
    const req = validateReportProbeSuccessRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    try {
      return this.runInTx((sql) => {
        const row = loadOrInitCircuitRow(sql, req.nowMs);
        if (
          row.state === "half_open" &&
          row.epoch === req.epoch &&
          row.probe_lease_id === req.probeLeaseId
        ) {
          const nextEpoch = row.epoch + 1;
          sql.exec(
            `UPDATE circuit_state
             SET state = 'closed',
                 epoch = ?,
                 consecutive_failures = 0,
                 open_until_ms = 0,
                 probe_lease_id = NULL,
                 probe_lease_expires_at_ms = 0,
                 updated_at_ms = ?
             WHERE id = 1`,
            nextEpoch,
            req.nowMs
          );
          return {
            ok: true,
            snapshot: {
              state: "closed",
              epoch: nextEpoch,
              openUntilMs: 0,
              consecutiveFailures: 0,
              probeLeaseExpiresAtMs: 0
            }
          };
        }
        return { ok: true, snapshot: toSnapshot(row) };
      });
    } catch {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
  }

  releaseAmbiguousProbe(
    rawReq: ReleaseAmbiguousProbeRequest
  ): SimpleCircuitOpResult {
    const req = validateReleaseAmbiguousProbeRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    try {
      return this.runInTx((sql) => {
        const row = loadOrInitCircuitRow(sql, req.nowMs);
        if (
          row.state === "half_open" &&
          row.epoch === req.epoch &&
          row.probe_lease_id === req.probeLeaseId
        ) {
          const nextEpoch = row.epoch + 1;
          const openUntilMs = req.nowMs + req.cooldownMs;
          sql.exec(
            `UPDATE circuit_state
             SET state = 'open',
                 epoch = ?,
                 open_until_ms = ?,
                 probe_lease_id = NULL,
                 probe_lease_expires_at_ms = 0,
                 updated_at_ms = ?
             WHERE id = 1`,
            nextEpoch,
            openUntilMs,
            req.nowMs
          );
          return {
            ok: true,
            snapshot: {
              state: "open",
              epoch: nextEpoch,
              openUntilMs,
              consecutiveFailures: row.consecutive_failures,
              probeLeaseExpiresAtMs: 0
            }
          };
        }
        return { ok: true, snapshot: toSnapshot(row) };
      });
    } catch {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
  }

  recordFailureAndAcquireFallback(
    rawReq: RecordFailureRequest
  ): RecordFailureResult {
    const req = validateRecordFailureRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    const utcDate = formatUtcDate(Math.floor(req.nowMs / 1000));
    const cutoffUtcDate = formatUtcDate(
      Math.floor(req.nowMs / 1000) - DEFAULT_BUDGET_RETENTION_DAYS * 86_400
    );

    try {
      return this.runInTx((sql) => {
        // Prune expired fallback leases and bounded old daily budget history
        sql.exec(`DELETE FROM fallback_leases WHERE expires_at_ms <= ?`, req.nowMs);
        sql.exec(
          `DELETE FROM fallback_daily_budget
           WHERE utc_date IN (
             SELECT utc_date FROM fallback_daily_budget WHERE utc_date < ? LIMIT 50
           )`,
          cutoffUtcDate
        );

        let row = loadOrInitCircuitRow(sql, req.nowMs);
        row = expireStaleProbeIfNeeded(sql, row, req.nowMs);

        const budgetRows = sql
          .exec(
            `SELECT used_count FROM fallback_daily_budget WHERE utc_date = ?`,
            utcDate
          )
          .toArray();
        const rawUsed = budgetRows[0]?.used_count;
        if (
          budgetRows.length > 0 &&
          (typeof rawUsed !== "number" ||
            !Number.isSafeInteger(rawUsed) ||
            rawUsed < 0)
        ) {
          return { ok: false, status: 503, error: "circuit_do_unavailable" };
        }
        const currentBudgetUsed = budgetRows.length > 0 ? (rawUsed as number) : 0;
        const remainingBefore = Math.max(0, req.dailyFallbackBudget - currentBudgetUsed);

        let eligibleForFallback = false;
        let denyReason:
          | "none"
          | "circuit_open"
          | "stale_epoch"
          | "half_open_busy"
          | "concurrency_limit"
          | "budget_exhausted" = "none";
        let retryAfterSeconds: string | null = null;
        let updatedRow: RawCircuitRow = row;

        if (req.isProbe) {
          if (
            row.state !== "half_open" ||
            row.epoch !== req.epoch ||
            !req.probeLeaseId ||
            row.probe_lease_id !== req.probeLeaseId
          ) {
            denyReason = "stale_epoch";
            retryAfterSeconds =
              row.state === "open"
                ? String(Math.max(1, Math.ceil((row.open_until_ms - req.nowMs) / 1000)))
                : "5";
          } else {
            const nextEpoch = row.epoch + 1;
            const openUntilMs = req.nowMs + req.cooldownMs;
            sql.exec(
              `UPDATE circuit_state
               SET state = 'open',
                   epoch = ?,
                   consecutive_failures = ?,
                   open_until_ms = ?,
                   probe_lease_id = NULL,
                   probe_lease_expires_at_ms = 0,
                   updated_at_ms = ?
               WHERE id = 1`,
              nextEpoch,
              req.failureThreshold,
              openUntilMs,
              req.nowMs
            );
            updatedRow = {
              state: "open",
              epoch: nextEpoch,
              consecutive_failures: req.failureThreshold,
              open_until_ms: openUntilMs,
              probe_lease_id: null,
              probe_lease_expires_at_ms: 0
            };
            eligibleForFallback = true;
          }
        } else if (row.state === "open") {
          if (req.nowMs < row.open_until_ms) {
            denyReason = "circuit_open";
            retryAfterSeconds = String(
              Math.max(1, Math.ceil((row.open_until_ms - req.nowMs) / 1000))
            );
          } else {
            // Cooldown had expired globally while a cold-start isolate still ran closed:
            // re-open cooldown deterministically and allow at most this transition request to evaluate fallback.
            const nextEpoch = row.epoch + 1;
            const openUntilMs = req.nowMs + req.cooldownMs;
            sql.exec(
              `UPDATE circuit_state
               SET state = 'open',
                   epoch = ?,
                   consecutive_failures = ?,
                   open_until_ms = ?,
                   probe_lease_id = NULL,
                   probe_lease_expires_at_ms = 0,
                   updated_at_ms = ?
               WHERE id = 1`,
              nextEpoch,
              req.failureThreshold,
              openUntilMs,
              req.nowMs
            );
            updatedRow = {
              state: "open",
              epoch: nextEpoch,
              consecutive_failures: req.failureThreshold,
              open_until_ms: openUntilMs,
              probe_lease_id: null,
              probe_lease_expires_at_ms: 0
            };
            eligibleForFallback = true;
          }
        } else if (row.state === "half_open") {
          denyReason = "half_open_busy";
          retryAfterSeconds = "5";
        } else {
          // row.state === "closed"
          const nextFailures = row.consecutive_failures + 1;
          if (nextFailures >= req.failureThreshold) {
            const nextEpoch = row.epoch + 1;
            const openUntilMs = req.nowMs + req.cooldownMs;
            sql.exec(
              `UPDATE circuit_state
               SET state = 'open',
                   epoch = ?,
                   consecutive_failures = ?,
                   open_until_ms = ?,
                   updated_at_ms = ?
               WHERE id = 1`,
              nextEpoch,
              nextFailures,
              openUntilMs,
              req.nowMs
            );
            updatedRow = {
              ...row,
              state: "open",
              epoch: nextEpoch,
              consecutive_failures: nextFailures,
              open_until_ms: openUntilMs
            };
          } else {
            sql.exec(
              `UPDATE circuit_state
               SET consecutive_failures = ?,
                   updated_at_ms = ?
               WHERE id = 1`,
              nextFailures,
              req.nowMs
            );
            updatedRow = {
              ...row,
              consecutive_failures: nextFailures
            };
          }
          eligibleForFallback = true;
        }

        if (!eligibleForFallback) {
          return {
            ok: true,
            allowFallback: false,
            fallbackLeaseId: null,
            denyReason,
            retryAfterSeconds,
            remainingDailyBudget: remainingBefore,
            snapshot: toSnapshot(updatedRow)
          };
        }

        // Enforce global concurrent Tavily fallback limit
        const activeRows = sql
          .exec(
            `SELECT COUNT(*) AS cnt FROM fallback_leases WHERE expires_at_ms > ?`,
            req.nowMs
          )
          .toArray();
        const activeLeases = Number(activeRows[0]?.cnt ?? 0);
        if (activeLeases >= req.maxFallbackInFlight) {
          return {
            ok: true,
            allowFallback: false,
            fallbackLeaseId: null,
            denyReason: "concurrency_limit",
            retryAfterSeconds: "5",
            remainingDailyBudget: remainingBefore,
            snapshot: toSnapshot(updatedRow)
          };
        }

        // Enforce daily UTC Tavily fallback budget
        if (currentBudgetUsed >= req.dailyFallbackBudget) {
          return {
            ok: true,
            allowFallback: false,
            fallbackLeaseId: null,
            denyReason: "budget_exhausted",
            retryAfterSeconds: "60",
            remainingDailyBudget: 0,
            snapshot: toSnapshot(updatedRow)
          };
        }

        const fallbackLeaseId = generateLeaseId("fbl");
        sql.exec(
          `INSERT INTO fallback_leases (lease_id, expires_at_ms) VALUES (?, ?)`,
          fallbackLeaseId,
          req.nowMs + req.fallbackLeaseTtlMs
        );
        sql.exec(
          `INSERT INTO fallback_daily_budget (utc_date, used_count, updated_at_ms)
           VALUES (?, 1, ?)
           ON CONFLICT(utc_date)
           DO UPDATE SET used_count = used_count + 1, updated_at_ms = excluded.updated_at_ms`,
          utcDate,
          req.nowMs
        );

        return {
          ok: true,
          allowFallback: true,
          fallbackLeaseId,
          denyReason: "none",
          retryAfterSeconds: null,
          remainingDailyBudget: Math.max(
            0,
            req.dailyFallbackBudget - (currentBudgetUsed + 1)
          ),
          snapshot: toSnapshot(updatedRow)
        };
      });
    } catch {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
  }

  acquireDirectFallbackLease(
    rawReq: AcquireDirectFallbackLeaseRequest
  ): DirectFallbackLeaseResult {
    const req = validateAcquireDirectFallbackLeaseRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    const utcDate = formatUtcDate(Math.floor(req.nowMs / 1000));
    const cutoffUtcDate = formatUtcDate(
      Math.floor(req.nowMs / 1000) - DEFAULT_BUDGET_RETENTION_DAYS * 86_400
    );

    try {
      return this.runInTx((sql) => {
        sql.exec(`DELETE FROM fallback_leases WHERE expires_at_ms <= ?`, req.nowMs);
        sql.exec(
          `DELETE FROM fallback_daily_budget
           WHERE utc_date IN (
             SELECT utc_date FROM fallback_daily_budget WHERE utc_date < ? LIMIT 50
           )`,
          cutoffUtcDate
        );

        const budgetRows = sql
          .exec(
            `SELECT used_count FROM fallback_daily_budget WHERE utc_date = ?`,
            utcDate
          )
          .toArray();
        const rawUsed = budgetRows[0]?.used_count;
        if (
          budgetRows.length > 0 &&
          (typeof rawUsed !== "number" ||
            !Number.isSafeInteger(rawUsed) ||
            rawUsed < 0)
        ) {
          return { ok: false, status: 503, error: "circuit_do_unavailable" };
        }
        const currentBudgetUsed = budgetRows.length > 0 ? (rawUsed as number) : 0;
        const remainingBefore = Math.max(
          0,
          req.dailyFallbackBudget - currentBudgetUsed
        );

        const activeRows = sql
          .exec(
            `SELECT COUNT(*) AS cnt FROM fallback_leases WHERE expires_at_ms > ?`,
            req.nowMs
          )
          .toArray();
        const activeLeases = Number(activeRows[0]?.cnt ?? 0);
        if (activeLeases >= req.maxFallbackInFlight) {
          return {
            ok: true,
            allowFallback: false,
            fallbackLeaseId: null,
            denyReason: "concurrency_limit",
            retryAfterSeconds: "5",
            remainingDailyBudget: remainingBefore
          };
        }

        if (currentBudgetUsed >= req.dailyFallbackBudget) {
          return {
            ok: true,
            allowFallback: false,
            fallbackLeaseId: null,
            denyReason: "budget_exhausted",
            retryAfterSeconds: "60",
            remainingDailyBudget: 0
          };
        }

        const fallbackLeaseId = generateLeaseId("fbl");
        sql.exec(
          `INSERT INTO fallback_leases (lease_id, expires_at_ms) VALUES (?, ?)`,
          fallbackLeaseId,
          req.nowMs + req.fallbackLeaseTtlMs
        );
        sql.exec(
          `INSERT INTO fallback_daily_budget (utc_date, used_count, updated_at_ms)
           VALUES (?, 1, ?)
           ON CONFLICT(utc_date)
           DO UPDATE SET used_count = used_count + 1, updated_at_ms = excluded.updated_at_ms`,
          utcDate,
          req.nowMs
        );

        return {
          ok: true,
          allowFallback: true,
          fallbackLeaseId,
          denyReason: "none",
          retryAfterSeconds: null,
          remainingDailyBudget: Math.max(
            0,
            req.dailyFallbackBudget - (currentBudgetUsed + 1)
          )
        };
      });
    } catch {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
  }

  releaseFallbackLease(
    rawReq: ReleaseFallbackLeaseRequest
  ): { readonly ok: boolean } {
    const req = validateReleaseFallbackLeaseRequest(rawReq);
    if (!req) {
      return { ok: false };
    }
    try {
      this.runInTx((sql) => {
        sql.exec(`DELETE FROM fallback_leases WHERE lease_id = ?`, req.leaseId);
      });
      return { ok: true };
    } catch {
      return { ok: false };
    }
  }

  async fetch(request: Request): Promise<Response> {
    let url: URL;
    try {
      url = new URL(request.url);
    } catch {
      return new Response(
        JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
        { status: 400, headers: { "Content-Type": "application/json" } }
      );
    }

    if (request.method !== "POST") {
      return new Response(
        JSON.stringify({ ok: false, status: 404, error: "not_found" }),
        { status: 404, headers: { "Content-Type": "application/json" } }
      );
    }

    let rawBody: unknown;
    try {
      rawBody = await request.json();
    } catch {
      return new Response(
        JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
        { status: 400, headers: { "Content-Type": "application/json" } }
      );
    }

    if (url.pathname === "/acquire-probe") {
      const result = this.acquireProbe(rawBody as AcquireProbeRequest);
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/report-probe-success") {
      const result = this.reportProbeSuccess(rawBody as ReportProbeSuccessRequest);
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/release-ambiguous-probe") {
      const result = this.releaseAmbiguousProbe(
        rawBody as ReleaseAmbiguousProbeRequest
      );
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/record-failure-and-acquire-fallback") {
      const result = this.recordFailureAndAcquireFallback(
        rawBody as RecordFailureRequest
      );
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/acquire-fallback-lease") {
      const result = this.acquireDirectFallbackLease(
        rawBody as AcquireDirectFallbackLeaseRequest
      );
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/release-fallback-lease") {
      const result = this.releaseFallbackLease(
        rawBody as ReleaseFallbackLeaseRequest
      );
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : 400,
        headers: { "Content-Type": "application/json" }
      });
    }

    return new Response(
      JSON.stringify({ ok: false, status: 404, error: "not_found" }),
      { status: 404, headers: { "Content-Type": "application/json" } }
    );
  }
}

function isValidSnapshot(raw: unknown): raw is GlobalCircuitSnapshot {
  if (!isPlainRecord(raw)) return false;
  return (
    isValidCircuitState(raw.state) &&
    isValidEpoch(raw.epoch) &&
    typeof raw.openUntilMs === "number" &&
    Number.isSafeInteger(raw.openUntilMs) &&
    raw.openUntilMs >= 0 &&
    typeof raw.consecutiveFailures === "number" &&
    Number.isSafeInteger(raw.consecutiveFailures) &&
    raw.consecutiveFailures >= 0 &&
    typeof raw.probeLeaseExpiresAtMs === "number" &&
    Number.isSafeInteger(raw.probeLeaseExpiresAtMs) &&
    raw.probeLeaseExpiresAtMs >= 0
  );
}

async function callCircuitDo(
  namespace: DurableObjectNamespaceLike | undefined,
  pathname: string,
  payload: unknown
): Promise<Record<string, unknown> | null> {
  if (!namespace) {
    return null;
  }
  try {
    const id = namespace.idFromName(PROVIDER_CIRCUIT_DO_NAME);
    const stub = namespace.get(id);
    const response = await stub.fetch(`https://provider-circuit-do.internal${pathname}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    if (!response.ok) {
      return null;
    }
    const raw: unknown = await response.json();
    if (!isPlainRecord(raw) || raw.ok !== true) {
      return null;
    }
    return raw;
  } catch {
    return null;
  }
}

export async function acquireGlobalProbePermit(
  namespace: DurableObjectNamespaceLike | undefined,
  req: AcquireProbeRequest
): Promise<AcquireProbeResult> {
  const raw = await callCircuitDo(namespace, "/acquire-probe", req);
  if (!raw || typeof raw.granted !== "boolean" || !isValidSnapshot(raw.snapshot)) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }
  if (raw.granted === true) {
    if (typeof raw.isProbe !== "boolean") {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
    if (raw.isProbe && !isValidLeaseId(raw.probeLeaseId)) {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
    return {
      ok: true,
      granted: true,
      isProbe: raw.isProbe,
      snapshot: raw.snapshot,
      probeLeaseId: typeof raw.probeLeaseId === "string" ? raw.probeLeaseId : null
    };
  }
  if (typeof raw.retryAfterSeconds !== "string" || !/^\d+$/.test(raw.retryAfterSeconds)) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }
  return {
    ok: true,
    granted: false,
    snapshot: raw.snapshot,
    retryAfterSeconds: raw.retryAfterSeconds
  };
}

export async function reportGlobalProbeSuccess(
  namespace: DurableObjectNamespaceLike | undefined,
  req: ReportProbeSuccessRequest
): Promise<SimpleCircuitOpResult> {
  const raw = await callCircuitDo(namespace, "/report-probe-success", req);
  if (!raw || !isValidSnapshot(raw.snapshot)) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }
  return { ok: true, snapshot: raw.snapshot };
}

export async function releaseGlobalAmbiguousProbe(
  namespace: DurableObjectNamespaceLike | undefined,
  req: ReleaseAmbiguousProbeRequest
): Promise<SimpleCircuitOpResult> {
  const raw = await callCircuitDo(namespace, "/release-ambiguous-probe", req);
  if (!raw || !isValidSnapshot(raw.snapshot)) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }
  return { ok: true, snapshot: raw.snapshot };
}

const VALID_DENY_REASONS = new Set([
  "none",
  "circuit_open",
  "stale_epoch",
  "half_open_busy",
  "concurrency_limit",
  "budget_exhausted"
]);

export async function recordGlobalExaFailureAndAcquireFallback(
  namespace: DurableObjectNamespaceLike | undefined,
  req: RecordFailureRequest
): Promise<RecordFailureResult> {
  const raw = await callCircuitDo(
    namespace,
    "/record-failure-and-acquire-fallback",
    req
  );
  if (
    !raw ||
    typeof raw.allowFallback !== "boolean" ||
    !isValidSnapshot(raw.snapshot) ||
    typeof raw.denyReason !== "string" ||
    !VALID_DENY_REASONS.has(raw.denyReason) ||
    typeof raw.remainingDailyBudget !== "number" ||
    !Number.isSafeInteger(raw.remainingDailyBudget) ||
    raw.remainingDailyBudget < 0
  ) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }

  if (raw.allowFallback) {
    if (!isValidLeaseId(raw.fallbackLeaseId)) {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
    return {
      ok: true,
      allowFallback: true,
      fallbackLeaseId: raw.fallbackLeaseId,
      denyReason: "none",
      retryAfterSeconds: null,
      remainingDailyBudget: raw.remainingDailyBudget,
      snapshot: raw.snapshot
    };
  }

  const retryAfterSeconds =
    typeof raw.retryAfterSeconds === "string" && /^\d+$/.test(raw.retryAfterSeconds)
      ? raw.retryAfterSeconds
      : null;

  return {
    ok: true,
    allowFallback: false,
    fallbackLeaseId: null,
    denyReason: raw.denyReason as
      | "none"
      | "circuit_open"
      | "stale_epoch"
      | "half_open_busy"
      | "concurrency_limit"
      | "budget_exhausted",
    retryAfterSeconds,
    remainingDailyBudget: raw.remainingDailyBudget,
    snapshot: raw.snapshot
  };
}

const VALID_DIRECT_DENY_REASONS = new Set([
  "none",
  "concurrency_limit",
  "budget_exhausted"
]);

export async function acquireGlobalDirectFallbackLease(
  namespace: DurableObjectNamespaceLike | undefined,
  req: AcquireDirectFallbackLeaseRequest
): Promise<DirectFallbackLeaseResult> {
  const raw = await callCircuitDo(namespace, "/acquire-fallback-lease", req);
  if (
    !raw ||
    typeof raw.allowFallback !== "boolean" ||
    typeof raw.denyReason !== "string" ||
    !VALID_DIRECT_DENY_REASONS.has(raw.denyReason) ||
    typeof raw.remainingDailyBudget !== "number" ||
    !Number.isSafeInteger(raw.remainingDailyBudget) ||
    raw.remainingDailyBudget < 0
  ) {
    return { ok: false, status: 503, error: "circuit_do_unavailable" };
  }

  if (raw.allowFallback) {
    if (!isValidLeaseId(raw.fallbackLeaseId)) {
      return { ok: false, status: 503, error: "circuit_do_unavailable" };
    }
    return {
      ok: true,
      allowFallback: true,
      fallbackLeaseId: raw.fallbackLeaseId,
      denyReason: "none",
      retryAfterSeconds: null,
      remainingDailyBudget: raw.remainingDailyBudget
    };
  }

  const retryAfterSeconds =
    typeof raw.retryAfterSeconds === "string" && /^\d+$/.test(raw.retryAfterSeconds)
      ? raw.retryAfterSeconds
      : null;

  return {
    ok: true,
    allowFallback: false,
    fallbackLeaseId: null,
    denyReason: raw.denyReason as
      | "none"
      | "concurrency_limit"
      | "budget_exhausted",
    retryAfterSeconds,
    remainingDailyBudget: raw.remainingDailyBudget
  };
}

export async function releaseGlobalFallbackLease(
  namespace: DurableObjectNamespaceLike | undefined,
  leaseId: string
): Promise<void> {
  if (!namespace || !isValidLeaseId(leaseId)) {
    return;
  }
  await callCircuitDo(namespace, "/release-fallback-lease", { leaseId });
}
