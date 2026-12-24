export type QuotaEndpointKey = "search" | "image_search" | "image";

export interface DailyQuotaLimits {
  readonly search: number;
  readonly image_search: number;
  readonly image: number;
}

/**
 * Conservative local/prototype daily UTC quota defaults per verified UID.
 * Final production limits can be adjusted via Worker Env vars
 * (DAILY_QUOTA_SEARCH / DAILY_QUOTA_IMAGE_SEARCH / DAILY_QUOTA_IMAGE) without changing code logic.
 */
export const DEFAULT_DAILY_QUOTA_LIMITS: DailyQuotaLimits = {
  search: 20,
  image_search: 5,
  image: 5
};

export const DEFAULT_REPLAY_RETENTION_CHECK_ENDPOINTS: readonly QuotaEndpointKey[] =
  ["image_search", "image"];
export const DEFAULT_MAX_USAGE_RETENTION_DAYS = 7;
export const DEFAULT_CLEANUP_BATCH_SIZE = 200;
export const DEFAULT_CLEANUP_ALARM_DELAY_MS = 60 * 60 * 1000; // 1 hour (replay-bearing DO)
export const DEFAULT_USAGE_CLEANUP_ALARM_DELAY_MS = 24 * 60 * 60 * 1000; // 24 hours (search-only DO)
export const DEFAULT_CLEANUP_CONTINUATION_DELAY_MS = 60 * 1000; // 1 minute when > 200 expired rows remain

const MAX_REASONABLE_UNIX_SECONDS = 4_102_444_800; // 2100-01-01T00:00:00Z
const SHA256_HEX_REGEX = /^[0-9a-f]{64}$/;
const SAFE_DEBIT_ID_REGEX = /^[A-Za-z0-9_-]{1,128}$/;
const UTC_DATE_REGEX = /^\d{4}-\d{2}-\d{2}$/;

export interface SqlCursorLike {
  toArray(): Array<Record<string, unknown>>;
}

export interface SqlStorageLike {
  exec(query: string, ...bindings: unknown[]): SqlCursorLike;
}

export interface DurableObjectStorageLike {
  readonly sql: SqlStorageLike;
  transactionSync<T>(closure: () => T): T;
  getAlarm?(): Promise<number | null>;
  setAlarm?(scheduledTime: number | Date): Promise<void>;
}

export interface DurableObjectAlarmInvocationInfo {
  readonly retryCount: number;
  readonly isRetry: boolean;
}

export interface DurableObjectStateLike {
  readonly storage: DurableObjectStorageLike;
  waitUntil?(promise: Promise<unknown>): void;
}

export interface DurableObjectStubLike {
  fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response>;
}

export interface DurableObjectNamespaceLike {
  idFromName(name: string): unknown;
  get(id: unknown): DurableObjectStubLike;
}

export interface QuotaCheckRequest {
  readonly endpoint: QuotaEndpointKey;
  readonly limit: number;
  readonly nowSeconds?: number;
  readonly appCheckJtiHash?: string | null;
  readonly appCheckExpiresAt?: number | null;
  /**
   * Optional opaque server-generated debit identifier used by Phase E for
   * idempotent debit/single-refund ledger tracking. Never sourced from client input.
   */
  readonly debitId?: string | null;
}

export interface QuotaRefundRequest {
  readonly debitId: string;
  readonly endpoint: QuotaEndpointKey;
  readonly utcDate: string;
}

export type QuotaCheckOutcome =
  | {
      readonly ok: true;
      readonly utcDate: string;
      readonly endpoint: QuotaEndpointKey;
      readonly remaining: number;
      readonly limit: number;
    }
  | {
      readonly ok: false;
      readonly status: 400 | 403 | 409 | 429 | 503;
      readonly error: string;
      readonly retryAfterSeconds?: string;
    };

export type QuotaRefundOutcome =
  | {
      readonly ok: true;
      readonly alreadyRefunded: boolean;
      readonly usedCount?: number;
    }
  | {
      readonly ok: false;
      readonly status: 400 | 403 | 404 | 503;
      readonly error: string;
    };

export interface CleanupBatchResult {
  readonly deletedReplay: number;
  readonly deletedUsage: number;
  readonly deletedDebits: number;
  readonly hasMoreExpired: boolean;
  readonly nextReplayExpirySeconds: number | null;
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isValidUnixSeconds(value: unknown): value is number {
  return (
    typeof value === "number" &&
    Number.isSafeInteger(value) &&
    value > 0 &&
    value < MAX_REASONABLE_UNIX_SECONDS
  );
}

function isValidLimit(value: unknown): value is number {
  return (
    typeof value === "number" &&
    Number.isSafeInteger(value) &&
    value >= 1 &&
    value <= 10_000
  );
}

function isValidEndpoint(value: unknown): value is QuotaEndpointKey {
  return value === "search" || value === "image_search" || value === "image";
}

function isValidUtcDateString(value: unknown): value is string {
  if (typeof value !== "string" || !UTC_DATE_REGEX.test(value)) {
    return false;
  }
  const parsed = new Date(`${value}T00:00:00.000Z`);
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}

export function validateQuotaCheckRequest(raw: unknown): QuotaCheckRequest | null {
  if (!isPlainRecord(raw)) {
    return null;
  }
  if (!isValidEndpoint(raw.endpoint)) {
    return null;
  }
  if (!isValidLimit(raw.limit)) {
    return null;
  }
  if (raw.nowSeconds !== undefined && !isValidUnixSeconds(raw.nowSeconds)) {
    return null;
  }

  const hasJtiHash =
    raw.appCheckJtiHash !== undefined && raw.appCheckJtiHash !== null;
  const hasJtiExp =
    raw.appCheckExpiresAt !== undefined && raw.appCheckExpiresAt !== null;

  if (hasJtiHash !== hasJtiExp) {
    return null;
  }
  if (hasJtiHash) {
    if (
      typeof raw.appCheckJtiHash !== "string" ||
      !SHA256_HEX_REGEX.test(raw.appCheckJtiHash)
    ) {
      return null;
    }
    if (!isValidUnixSeconds(raw.appCheckExpiresAt)) {
      return null;
    }
  }

  if (raw.debitId !== undefined && raw.debitId !== null) {
    if (
      typeof raw.debitId !== "string" ||
      !SAFE_DEBIT_ID_REGEX.test(raw.debitId)
    ) {
      return null;
    }
  }

  return {
    endpoint: raw.endpoint,
    limit: raw.limit,
    nowSeconds: raw.nowSeconds,
    appCheckJtiHash: hasJtiHash ? (raw.appCheckJtiHash as string) : null,
    appCheckExpiresAt: hasJtiExp ? (raw.appCheckExpiresAt as number) : null,
    debitId:
      raw.debitId !== undefined && raw.debitId !== null
        ? (raw.debitId as string)
        : null
  };
}

export function validateQuotaRefundRequest(raw: unknown): QuotaRefundRequest | null {
  if (!isPlainRecord(raw)) {
    return null;
  }
  if (typeof raw.debitId !== "string" || !SAFE_DEBIT_ID_REGEX.test(raw.debitId)) {
    return null;
  }
  if (!isValidEndpoint(raw.endpoint)) {
    return null;
  }
  if (!isValidUtcDateString(raw.utcDate)) {
    return null;
  }
  return {
    debitId: raw.debitId,
    endpoint: raw.endpoint,
    utcDate: raw.utcDate
  };
}

export function resolveQuotaEndpoint(pathname: string): QuotaEndpointKey | null {
  if (pathname === "/v1/proxy/search") {
    return "search";
  }
  if (pathname === "/v1/proxy/image-search") {
    return "image_search";
  }
  if (pathname === "/v1/proxy/image") {
    return "image";
  }
  return null;
}

export function resolveDailyQuotaLimits(
  envLimits?: {
    readonly DAILY_QUOTA_SEARCH?: string;
    readonly DAILY_QUOTA_IMAGE_SEARCH?: string;
    readonly DAILY_QUOTA_IMAGE?: string;
  },
  overrides?: Partial<DailyQuotaLimits>
): DailyQuotaLimits {
  function parsePositiveLimit(raw: string | undefined, fallback: number): number {
    if (!raw || !/^\d+$/.test(raw.trim())) {
      return fallback;
    }
    const parsed = Number.parseInt(raw.trim(), 10);
    return isValidLimit(parsed) ? parsed : fallback;
  }

  const searchOverride =
    overrides?.search !== undefined && isValidLimit(overrides.search)
      ? overrides.search
      : undefined;
  const imageSearchOverride =
    overrides?.image_search !== undefined && isValidLimit(overrides.image_search)
      ? overrides.image_search
      : undefined;
  const imageOverride =
    overrides?.image !== undefined && isValidLimit(overrides.image)
      ? overrides.image
      : undefined;

  const resolvedImage =
    imageOverride ??
    parsePositiveLimit(
      envLimits?.DAILY_QUOTA_IMAGE,
      DEFAULT_DAILY_QUOTA_LIMITS.image
    );
  const imageSearchFallback = parsePositiveLimit(
    envLimits?.DAILY_QUOTA_IMAGE,
    DEFAULT_DAILY_QUOTA_LIMITS.image_search
  );

  return {
    search:
      searchOverride ??
      parsePositiveLimit(
        envLimits?.DAILY_QUOTA_SEARCH,
        DEFAULT_DAILY_QUOTA_LIMITS.search
      ),
    image_search:
      imageSearchOverride ??
      parsePositiveLimit(envLimits?.DAILY_QUOTA_IMAGE_SEARCH, imageSearchFallback),
    image: resolvedImage
  };
}

export function formatUtcDate(nowSeconds: number): string {
  return new Date(nowSeconds * 1000).toISOString().slice(0, 10);
}

/**
 * Computes UTC seconds until next 00:00:00 UTC for informative Retry-After headers.
 */
export function secondsUntilNextUtcDay(nowSeconds: number): number {
  const nextMidnight = Math.floor(nowSeconds / 86_400) * 86_400 + 86_400;
  return Math.max(60, nextMidnight - nowSeconds);
}

export async function sha256Hex(value: string): Promise<string> {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(value)
  );
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (const byte of bytes) {
    hex += byte.toString(16).padStart(2, "0");
  }
  return hex;
}

function initQuotaSchema(sql: SqlStorageLike): void {
  sql.exec(`
    CREATE TABLE IF NOT EXISTS daily_usage (
      utc_date TEXT NOT NULL,
      endpoint TEXT NOT NULL,
      request_count INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (utc_date, endpoint)
    )
  `);
  sql.exec(`
    CREATE TABLE IF NOT EXISTS replay_tokens (
      token_id_hash TEXT PRIMARY KEY,
      endpoint TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    )
  `);
  sql.exec(`
    CREATE INDEX IF NOT EXISTS idx_replay_expires ON replay_tokens(expires_at)
  `);
  sql.exec(`
    CREATE TABLE IF NOT EXISTS quota_debits (
      debit_id TEXT PRIMARY KEY,
      utc_date TEXT NOT NULL,
      endpoint TEXT NOT NULL,
      status TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    )
  `);
  sql.exec(`
    CREATE INDEX IF NOT EXISTS idx_quota_debits_expires ON quota_debits(expires_at)
  `);
}

function cleanupExpiredRowsSync(
  sql: SqlStorageLike,
  nowSeconds: number,
  batchSize = DEFAULT_CLEANUP_BATCH_SIZE
): CleanupBatchResult {
  const clampedBatch = Math.min(Math.max(1, Math.floor(batchSize)), DEFAULT_CLEANUP_BATCH_SIZE);
  const cutoffUtcDate = formatUtcDate(
    nowSeconds - DEFAULT_MAX_USAGE_RETENTION_DAYS * 86_400
  );

  // 1. Bounded expired replay_tokens batch (uses idx_replay_expires)
  const expiredReplayRows = sql
    .exec(
      `SELECT token_id_hash FROM replay_tokens WHERE expires_at <= ? LIMIT ?`,
      nowSeconds,
      clampedBatch
    )
    .toArray();
  const deletedReplay = expiredReplayRows.length;
  if (deletedReplay > 0) {
    sql.exec(
      `DELETE FROM replay_tokens
       WHERE token_id_hash IN (
         SELECT token_id_hash FROM replay_tokens
         WHERE expires_at <= ?
         LIMIT ?
       )`,
      nowSeconds,
      clampedBatch
    );
  }

  // 2. Bounded old daily_usage batch (> 7 UTC days old)
  const expiredUsageCountRow = sql
    .exec(
      `SELECT COUNT(*) AS cnt FROM (
         SELECT 1 FROM daily_usage WHERE utc_date < ? LIMIT ?
       )`,
      cutoffUtcDate,
      clampedBatch
    )
    .toArray();
  const deletedUsage = Number(expiredUsageCountRow[0]?.cnt ?? 0);
  if (deletedUsage > 0) {
    sql.exec(
      `DELETE FROM daily_usage
       WHERE rowid IN (
         SELECT rowid FROM daily_usage
         WHERE utc_date < ?
         LIMIT ?
       )`,
      cutoffUtcDate,
      clampedBatch
    );
  }

  // 3. Bounded expired quota_debits batch (uses idx_quota_debits_expires)
  const expiredDebitCountRow = sql
    .exec(
      `SELECT COUNT(*) AS cnt FROM (
         SELECT 1 FROM quota_debits WHERE expires_at <= ? LIMIT ?
       )`,
      nowSeconds,
      clampedBatch
    )
    .toArray();
  const deletedDebits = Number(expiredDebitCountRow[0]?.cnt ?? 0);
  if (deletedDebits > 0) {
    sql.exec(
      `DELETE FROM quota_debits
       WHERE debit_id IN (
         SELECT debit_id FROM quota_debits
         WHERE expires_at <= ?
         LIMIT ?
       )`,
      nowSeconds,
      clampedBatch
    );
  }

  // 4. O(1) LIMIT 1 checks for remaining expired rows (no full table scan)
  const moreReplay =
    sql
      .exec(`SELECT 1 AS hit FROM replay_tokens WHERE expires_at <= ? LIMIT 1`, nowSeconds)
      .toArray().length > 0;
  const moreUsage =
    sql
      .exec(`SELECT 1 AS hit FROM daily_usage WHERE utc_date < ? LIMIT 1`, cutoffUtcDate)
      .toArray().length > 0;
  const moreDebits =
    sql
      .exec(`SELECT 1 AS hit FROM quota_debits WHERE expires_at <= ? LIMIT 1`, nowSeconds)
      .toArray().length > 0;

  // 5. Indexed MIN lookup for next future replay expiry (null when empty)
  const nextReplayRow = sql
    .exec(
      `SELECT MIN(expires_at) AS next_exp FROM replay_tokens WHERE expires_at > ?`,
      nowSeconds
    )
    .toArray();
  const rawNextExp = nextReplayRow[0]?.next_exp;
  const nextReplayExpirySeconds =
    typeof rawNextExp === "number" && Number.isFinite(rawNextExp)
      ? rawNextExp
      : null;

  return {
    deletedReplay,
    deletedUsage,
    deletedDebits,
    hasMoreExpired: moreReplay || moreUsage || moreDebits,
    nextReplayExpirySeconds
  };
}

/**
 * SQLite-backed Durable Object instantiated once per verified Firebase UID (`idFromName(uid)`).
 * Provides atomic per-UTC-day endpoint quota checks, optional idempotent debit/single-refund
 * tracking for Phase E, Worker-local hashed `jti` replay deduplication on supported endpoints,
 * and bounded alarm-driven cleanup.
 *
 * Replay Policy Note:
 * - Local `jti` tracking is Worker-local, per-UID, and applies only when the verified App Check
 *   token contains a `jti` claim. Missing `jti` does NOT provide replay protection.
 * - This is NOT equivalent to Google's official `verifyAppCheckToken` (`consume: true`).
 *
 * Phase E Quota Debit/Refund Policy (no external APIs connected yet):
 * - Debit quota atomically BEFORE dispatching an upstream request.
 * - Only explicit server-side upstream failures matching an existing `debitId` may refund,
 *   and at most once (`quota_debits.status`: "debited" -> "refunded").
 * - Client retries, 4xx client errors, and unknown-outcome timeouts do NOT auto-refund
 *   (prevents unlimited free retries and avoids assuming provider-specific refund guarantees).
 */
export class UserQuotaDO {
  private readonly ctx: DurableObjectStateLike;
  private readonly storage: DurableObjectStorageLike;
  private schemaInitialized = false;

  constructor(ctx: DurableObjectStateLike) {
    this.ctx = ctx;
    this.storage = ctx.storage;
  }

  checkAndConsume(rawReq: QuotaCheckRequest): QuotaCheckOutcome {
    const req = validateQuotaCheckRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    const nowSeconds = req.nowSeconds ?? Math.floor(Date.now() / 1000);
    const utcDate = formatUtcDate(nowSeconds);
    const shouldInitSchema = !this.schemaInitialized;

    try {
      const outcome = this.storage.transactionSync<QuotaCheckOutcome>(() => {
        if (shouldInitSchema) {
          initQuotaSchema(this.storage.sql);
        }
        const sql = this.storage.sql;

        // 1. Optional idempotent debit guard (prevents double-debit on internal retry)
        if (req.debitId) {
          const existingDebit = sql
            .exec(
              `SELECT status FROM quota_debits WHERE debit_id = ?`,
              req.debitId
            )
            .toArray();
          if (existingDebit.length > 0) {
            return {
              ok: false,
              status: 409,
              error: "duplicate_debit"
            };
          }
        }

        // 2. Optional Worker-local replay protection when hashed jti is provided
        if (
          req.appCheckJtiHash &&
          DEFAULT_REPLAY_RETENTION_CHECK_ENDPOINTS.includes(req.endpoint)
        ) {
          const existingReplay = sql
            .exec(
              `SELECT expires_at FROM replay_tokens
               WHERE token_id_hash = ? AND expires_at > ?`,
              req.appCheckJtiHash,
              nowSeconds
            )
            .toArray();
          if (existingReplay.length > 0) {
            return {
              ok: false,
              status: 403,
              error: "app_check_replay_detected"
            };
          }
        }

        // 3. Read current daily usage for this UTC day and endpoint
        const rows = sql
          .exec(
            `SELECT request_count FROM daily_usage
             WHERE utc_date = ? AND endpoint = ?`,
            utcDate,
            req.endpoint
          )
          .toArray();
        const rawCurrentCount = rows[0]?.request_count;
        if (
          rows.length > 0 &&
          (typeof rawCurrentCount !== "number" ||
            !Number.isSafeInteger(rawCurrentCount) ||
            rawCurrentCount < 0)
        ) {
          return { ok: false, status: 503, error: "quota_unavailable" };
        }
        const currentCount = rows.length > 0 ? (rawCurrentCount as number) : 0;

        if (currentCount >= req.limit) {
          return {
            ok: false,
            status: 429,
            error: "daily_quota_exceeded",
            retryAfterSeconds: String(secondsUntilNextUtcDay(nowSeconds))
          };
        }

        // 4. Commit replay marker, optional debit ledger row, and atomic increment only after all checks pass
        if (
          req.appCheckJtiHash &&
          req.appCheckExpiresAt &&
          DEFAULT_REPLAY_RETENTION_CHECK_ENDPOINTS.includes(req.endpoint)
        ) {
          sql.exec(
            `INSERT OR REPLACE INTO replay_tokens (token_id_hash, endpoint, expires_at)
             VALUES (?, ?, ?)`,
            req.appCheckJtiHash,
            req.endpoint,
            req.appCheckExpiresAt
          );
        }

        if (req.debitId) {
          const debitExpiresAt =
            nowSeconds + DEFAULT_MAX_USAGE_RETENTION_DAYS * 86_400;
          sql.exec(
            `INSERT INTO quota_debits (debit_id, utc_date, endpoint, status, expires_at)
             VALUES (?, ?, ?, 'debited', ?)`,
            req.debitId,
            utcDate,
            req.endpoint,
            debitExpiresAt
          );
        }

        sql.exec(
          `INSERT INTO daily_usage (utc_date, endpoint, request_count, updated_at)
           VALUES (?, ?, 1, ?)
           ON CONFLICT(utc_date, endpoint)
           DO UPDATE SET request_count = request_count + 1, updated_at = excluded.updated_at`,
          utcDate,
          req.endpoint,
          nowSeconds
        );

        const nextCount = currentCount + 1;
        return {
          ok: true,
          utcDate,
          endpoint: req.endpoint,
          remaining: Math.max(0, req.limit - nextCount),
          limit: req.limit
        };
      });

      // Mark schema initialized strictly AFTER transactionSync commits successfully.
      if (shouldInitSchema) {
        this.schemaInitialized = true;
      }

      return outcome;
    } catch {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }
  }

  refundDebit(rawReq: QuotaRefundRequest): QuotaRefundOutcome {
    const req = validateQuotaRefundRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    const shouldInitSchema = !this.schemaInitialized;
    try {
      const outcome = this.storage.transactionSync<QuotaRefundOutcome>(() => {
        if (shouldInitSchema) {
          initQuotaSchema(this.storage.sql);
        }
        const sql = this.storage.sql;

        const existing = sql
          .exec(
            `SELECT utc_date, endpoint, status FROM quota_debits WHERE debit_id = ?`,
            req.debitId
          )
          .toArray();
        if (existing.length === 0) {
          return { ok: false, status: 404, error: "debit_not_found" };
        }
        const row = existing[0];
        if (row.utc_date !== req.utcDate || row.endpoint !== req.endpoint) {
          return { ok: false, status: 403, error: "forbidden" };
        }
        if (row.status === "refunded") {
          const currentRows = sql
            .exec(
              `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`,
              req.utcDate,
              req.endpoint
            )
            .toArray();
          if (currentRows.length === 0) {
            return { ok: true, alreadyRefunded: true };
          }
          const rawCurrent = currentRows[0]?.request_count;
          if (
            typeof rawCurrent !== "number" ||
            !Number.isSafeInteger(rawCurrent) ||
            rawCurrent < 0
          ) {
            return { ok: false, status: 503, error: "quota_unavailable" };
          }
          return {
            ok: true,
            alreadyRefunded: true,
            usedCount: rawCurrent
          };
        }

        // Only explicit "debited" records may transition to "refunded" and decrement usage.
        if (row.status !== "debited") {
          return { ok: false, status: 503, error: "quota_unavailable" };
        }

        sql.exec(
          `UPDATE quota_debits SET status = 'refunded' WHERE debit_id = ? AND status = 'debited'`,
          req.debitId
        );
        sql.exec(
          `UPDATE daily_usage
           SET request_count = CASE WHEN request_count > 0 THEN request_count - 1 ELSE 0 END
           WHERE utc_date = ? AND endpoint = ?`,
          req.utcDate,
          req.endpoint
        );
        const updatedRows = sql
          .exec(
            `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`,
            req.utcDate,
            req.endpoint
          )
          .toArray();
        if (updatedRows.length === 0) {
          return { ok: true, alreadyRefunded: false };
        }
        const rawUpdated = updatedRows[0]?.request_count;
        if (
          typeof rawUpdated !== "number" ||
          !Number.isSafeInteger(rawUpdated) ||
          rawUpdated < 0
        ) {
          // Throw to roll back both UPDATEs inside transactionSync so state stays consistent.
          throw new Error("corrupt_request_count");
        }
        return {
          ok: true,
          alreadyRefunded: false,
          usedCount: rawUpdated
        };
      });

      if (shouldInitSchema) {
        this.schemaInitialized = true;
      }

      return outcome;
    } catch {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }
  }

  runBoundedCleanup(
    nowSeconds = Math.floor(Date.now() / 1000),
    batchSize = DEFAULT_CLEANUP_BATCH_SIZE
  ): CleanupBatchResult {
    const shouldInitSchema = !this.schemaInitialized;
    const result = this.storage.transactionSync(() => {
      if (shouldInitSchema) {
        initQuotaSchema(this.storage.sql);
      }
      return cleanupExpiredRowsSync(this.storage.sql, nowSeconds, batchSize);
    });
    if (shouldInitSchema) {
      this.schemaInitialized = true;
    }
    return result;
  }

  async scheduleCleanupAlarmIfUnset(
    nowMs: number,
    delayMs: number
  ): Promise<void> {
    if (!this.storage.getAlarm || !this.storage.setAlarm) {
      return;
    }
    try {
      const existing = await this.storage.getAlarm();
      if (existing === null) {
        await this.storage.setAlarm(nowMs + delayMs);
      }
    } catch {
      // Alarm scheduling failure must not fail an already-committed quota debit.
    }
  }

  private scheduleAlarmSafely(nowMs: number, delayMs: number): Promise<void> {
    const promise = this.scheduleCleanupAlarmIfUnset(nowMs, delayMs);
    if (typeof this.ctx.waitUntil === "function") {
      this.ctx.waitUntil(promise);
      return Promise.resolve();
    }
    return promise;
  }

  /**
   * Deterministic cleanup runner used both by Cloudflare's `alarm(alarmInfo)` entrypoint
   * and by local tests needing an explicit `nowSecondsOverride` and cleanup stats.
   */
  async runScheduledCleanup(nowSecondsOverride?: number): Promise<CleanupBatchResult> {
    const nowSeconds =
      nowSecondsOverride !== undefined && isValidUnixSeconds(nowSecondsOverride)
        ? nowSecondsOverride
        : Math.floor(Date.now() / 1000);
    const nowMs = nowSeconds * 1000;
    const result = this.runBoundedCleanup(nowSeconds);

    if (this.storage.setAlarm) {
      try {
        if (result.hasMoreExpired) {
          await this.storage.setAlarm(nowMs + DEFAULT_CLEANUP_CONTINUATION_DELAY_MS);
        } else if (result.nextReplayExpirySeconds !== null) {
          // Single wake-up strictly at the next replay token expiry (not an endless hourly loop).
          const targetMs = Math.max(
            nowMs + DEFAULT_CLEANUP_CONTINUATION_DELAY_MS,
            (result.nextReplayExpirySeconds + 1) * 1000
          );
          await this.storage.setAlarm(targetMs);
        }
      } catch {
        // Ignore transient alarm scheduling failures cleanly.
      }
    }

    return result;
  }

  async alarm(_alarmInfo?: DurableObjectAlarmInvocationInfo): Promise<void> {
    await this.runScheduledCleanup();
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

    if (url.pathname === "/check-and-consume") {
      let rawBody: unknown;
      try {
        rawBody = await request.json();
      } catch {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const validated = validateQuotaCheckRequest(rawBody);
      if (!validated) {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const result = this.checkAndConsume(validated);
      if (result.ok) {
        const nowMs = (validated.nowSeconds ?? Math.floor(Date.now() / 1000)) * 1000;
        const delayMs = validated.appCheckJtiHash
          ? DEFAULT_CLEANUP_ALARM_DELAY_MS
          : DEFAULT_USAGE_CLEANUP_ALARM_DELAY_MS;
        await this.scheduleAlarmSafely(nowMs, delayMs);
      }

      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    if (url.pathname === "/refund-debit") {
      let rawBody: unknown;
      try {
        rawBody = await request.json();
      } catch {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const validated = validateQuotaRefundRequest(rawBody);
      if (!validated) {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const result = this.refundDebit(validated);
      return new Response(JSON.stringify(result), {
        status: result.ok ? 200 : result.status,
        headers: { "Content-Type": "application/json" }
      });
    }

    return new Response(
      JSON.stringify({ ok: false, status: 404, error: "not_found" }),
      { status: 404, headers: { "Content-Type": "application/json" } }
    );
  }
}

const ALLOWED_DO_ERROR_STATUSES = new Set([403, 409, 429, 503]);

export async function checkAndConsumeDailyQuota(
  namespace: DurableObjectNamespaceLike | undefined,
  verifiedUid: string,
  req: QuotaCheckRequest
): Promise<QuotaCheckOutcome> {
  if (!namespace || !verifiedUid) {
    return { ok: false, status: 503, error: "quota_unavailable" };
  }

  const validatedReq = validateQuotaCheckRequest(req);
  if (!validatedReq) {
    return { ok: false, status: 503, error: "quota_unavailable" };
  }

  try {
    const id = namespace.idFromName(verifiedUid);
    const stub = namespace.get(id);
    const response = await stub.fetch("https://quota-do.internal/check-and-consume", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(validatedReq)
    });

    const raw: unknown = await response.json();
    if (!isPlainRecord(raw) || typeof raw.ok !== "boolean") {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }

    if (raw.ok === true) {
      if (
        !response.ok ||
        !isValidUtcDateString(raw.utcDate) ||
        raw.endpoint !== validatedReq.endpoint ||
        typeof raw.remaining !== "number" ||
        !Number.isSafeInteger(raw.remaining) ||
        raw.remaining < 0 ||
        raw.limit !== validatedReq.limit
      ) {
        return { ok: false, status: 503, error: "quota_unavailable" };
      }
      return {
        ok: true,
        utcDate: raw.utcDate,
        endpoint: validatedReq.endpoint,
        remaining: raw.remaining,
        limit: raw.limit
      };
    }

    if (
      response.ok ||
      typeof raw.status !== "number" ||
      !ALLOWED_DO_ERROR_STATUSES.has(raw.status) ||
      raw.status !== response.status ||
      typeof raw.error !== "string" ||
      raw.error.length === 0 ||
      raw.error.length > 64
    ) {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }

    const retryAfterSeconds =
      typeof raw.retryAfterSeconds === "string" && /^\d+$/.test(raw.retryAfterSeconds)
        ? raw.retryAfterSeconds
        : undefined;

    return {
      ok: false,
      status: raw.status as 403 | 409 | 429 | 503,
      error: raw.error,
      ...(retryAfterSeconds ? { retryAfterSeconds } : {})
    };
  } catch {
    return { ok: false, status: 503, error: "quota_unavailable" };
  }
}

const ALLOWED_REFUND_ERROR_STATUSES = new Set([400, 403, 404, 503]);

/**
 * Server-side helper for Phase E idempotent single-refunds against UserQuotaDO.
 * Strictly validates both HTTP status and JSON shape; fails closed with 503
 * (never silently claims success on errors or malformed DO responses).
 */
export async function refundDailyQuota(
  namespace: DurableObjectNamespaceLike | undefined,
  verifiedUid: string,
  req: QuotaRefundRequest
): Promise<QuotaRefundOutcome> {
  if (!namespace || !verifiedUid || verifiedUid.trim() !== verifiedUid) {
    return { ok: false, status: 503, error: "quota_unavailable" };
  }

  const validatedReq = validateQuotaRefundRequest(req);
  if (!validatedReq) {
    return { ok: false, status: 400, error: "invalid_request" };
  }

  try {
    const id = namespace.idFromName(verifiedUid);
    const stub = namespace.get(id);
    const response = await stub.fetch("https://quota-do.internal/refund-debit", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(validatedReq)
    });

    const raw: unknown = await response.json();
    if (!isPlainRecord(raw) || typeof raw.ok !== "boolean") {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }

    if (raw.ok === true) {
      if (!response.ok || typeof raw.alreadyRefunded !== "boolean") {
        return { ok: false, status: 503, error: "quota_unavailable" };
      }
      if (raw.usedCount !== undefined) {
        if (
          typeof raw.usedCount !== "number" ||
          !Number.isSafeInteger(raw.usedCount) ||
          raw.usedCount < 0
        ) {
          return { ok: false, status: 503, error: "quota_unavailable" };
        }
        return {
          ok: true,
          alreadyRefunded: raw.alreadyRefunded,
          usedCount: raw.usedCount
        };
      }
      return {
        ok: true,
        alreadyRefunded: raw.alreadyRefunded
      };
    }

    if (
      response.ok ||
      typeof raw.status !== "number" ||
      !ALLOWED_REFUND_ERROR_STATUSES.has(raw.status) ||
      raw.status !== response.status ||
      typeof raw.error !== "string" ||
      raw.error.length === 0 ||
      raw.error.length > 64
    ) {
      return { ok: false, status: 503, error: "quota_unavailable" };
    }

    return {
      ok: false,
      status: raw.status as 400 | 403 | 404 | 503,
      error: raw.error
    };
  } catch {
    return { ok: false, status: 503, error: "quota_unavailable" };
  }
}
