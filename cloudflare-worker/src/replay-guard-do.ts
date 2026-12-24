import type {
  DurableObjectAlarmInvocationInfo,
  DurableObjectNamespaceLike,
  DurableObjectStateLike,
  DurableObjectStorageLike,
  QuotaEndpointKey,
  SqlStorageLike
} from "./user-quota-do.ts";

export type ReplayScopeKey = "image_search" | "image";

export const REPLAY_GUARD_SHARD_COUNT = 16;
export const DEFAULT_REPLAY_CLEANUP_BATCH_SIZE = 200;
export const DEFAULT_REPLAY_CLEANUP_ALARM_DELAY_MS = 60 * 60 * 1000; // 1 hour max initial delay
export const DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS = 60 * 1000; // 1 minute continuation when > 200 expired rows remain

const MAX_REASONABLE_UNIX_SECONDS = 4_102_444_800; // 2100-01-01T00:00:00Z
const SHA256_HEX_REGEX = /^[0-9a-f]{64}$/;

export interface ReplayCheckRequest {
  readonly scope: ReplayScopeKey;
  readonly jtiHash: string;
  readonly expiresAt: number;
  readonly nowSeconds?: number;
}

export type ReplayCheckOutcome =
  | { readonly ok: true }
  | { readonly ok: false; readonly status: 400 | 403 | 503; readonly error: string };

export type GlobalReplayCheckOutcome =
  | { readonly ok: true }
  | { readonly ok: false; readonly status: 403 | 503; readonly error: string };

export interface ReplayCleanupBatchResult {
  readonly deletedReplay: number;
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

export function isReplayScopeKey(value: unknown): value is ReplayScopeKey {
  return value === "image_search" || value === "image";
}

export function isReplayProtectedEndpoint(
  endpoint: QuotaEndpointKey
): endpoint is ReplayScopeKey {
  return endpoint === "image_search" || endpoint === "image";
}

export function isValidJtiHash(value: unknown): value is string {
  return typeof value === "string" && SHA256_HEX_REGEX.test(value);
}

/**
 * Computes deterministic 16-shard index (0..15) from the leading hex nibble of a
 * SHA-256 `jtiHash`.
 */
export function getReplayShardIndex(jtiHash: string): number {
  if (!isValidJtiHash(jtiHash)) {
    throw new Error("invalid_jti_hash");
  }
  return Number.parseInt(jtiHash[0], 16);
}

/**
 * Maps a validated 64-char hex `jtiHash` deterministically to one of 16 shard names:
 * `replay-shard:0` .. `replay-shard:f`.
 */
export function getReplayShardName(jtiHash: string): string {
  const shardIndex = getReplayShardIndex(jtiHash);
  return `replay-shard:${shardIndex.toString(16)}`;
}

export function validateReplayCheckRequest(raw: unknown): ReplayCheckRequest | null {
  if (!isPlainRecord(raw)) {
    return null;
  }
  if (!isReplayScopeKey(raw.scope)) {
    return null;
  }
  if (!isValidJtiHash(raw.jtiHash)) {
    return null;
  }
  if (!isValidUnixSeconds(raw.expiresAt)) {
    return null;
  }
  if (raw.nowSeconds !== undefined && !isValidUnixSeconds(raw.nowSeconds)) {
    return null;
  }

  return {
    scope: raw.scope,
    jtiHash: raw.jtiHash,
    expiresAt: raw.expiresAt,
    ...(raw.nowSeconds !== undefined ? { nowSeconds: raw.nowSeconds } : {})
  };
}

function initReplayGuardSchema(sql: SqlStorageLike): void {
  const cols = sql.exec(`PRAGMA table_info(replay_tokens)`).toArray();
  const pkCols = cols.filter((col) => Number(col.pk ?? 0) > 0);
  const needsUnifiedPkMigration =
    cols.length > 0 &&
    (pkCols.length !== 1 || pkCols[0]?.name !== "token_id_hash");

  if (needsUnifiedPkMigration) {
    sql.exec(`DROP TABLE IF EXISTS replay_tokens_v2`);
    sql.exec(`
      CREATE TABLE replay_tokens_v2 (
        token_id_hash TEXT PRIMARY KEY,
        scope TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      )
    `);
    sql.exec(`
      INSERT OR IGNORE INTO replay_tokens_v2 (token_id_hash, scope, expires_at)
      SELECT
        token_id_hash,
        MIN(scope) AS scope,
        MAX(expires_at) AS expires_at
      FROM replay_tokens
      GROUP BY token_id_hash
    `);
    sql.exec(`DROP TABLE replay_tokens`);
    sql.exec(`ALTER TABLE replay_tokens_v2 RENAME TO replay_tokens`);
  } else {
    sql.exec(`
      CREATE TABLE IF NOT EXISTS replay_tokens (
        token_id_hash TEXT PRIMARY KEY,
        scope TEXT NOT NULL,
        expires_at INTEGER NOT NULL
      )
    `);
  }

  sql.exec(`
    CREATE INDEX IF NOT EXISTS idx_replay_guard_expires ON replay_tokens(expires_at)
  `);
}

function cleanupExpiredReplaySync(
  sql: SqlStorageLike,
  nowSeconds: number,
  batchSize = DEFAULT_REPLAY_CLEANUP_BATCH_SIZE
): ReplayCleanupBatchResult {
  const clampedBatch = Math.min(
    Math.max(1, Math.floor(batchSize)),
    DEFAULT_REPLAY_CLEANUP_BATCH_SIZE
  );

  // 1. Bounded expired batch check and deletion using idx_replay_guard_expires
  const countRow = sql
    .exec(
      `SELECT COUNT(*) AS cnt FROM (
         SELECT 1 FROM replay_tokens WHERE expires_at <= ? LIMIT ?
       )`,
      nowSeconds,
      clampedBatch
    )
    .toArray();
  const deletedReplay = Number(countRow[0]?.cnt ?? 0);

  if (deletedReplay > 0) {
    sql.exec(
      `DELETE FROM replay_tokens
       WHERE rowid IN (
         SELECT rowid FROM replay_tokens
         WHERE expires_at <= ?
         LIMIT ?
       )`,
      nowSeconds,
      clampedBatch
    );
  }

  // 2. O(1) LIMIT 1 check for remaining expired rows
  const hasMoreExpired =
    sql
      .exec(`SELECT 1 AS hit FROM replay_tokens WHERE expires_at <= ? LIMIT 1`, nowSeconds)
      .toArray().length > 0;

  // 3. Indexed MIN lookup for next future expiry (null when shard is empty)
  const nextRow = sql
    .exec(
      `SELECT MIN(expires_at) AS next_exp FROM replay_tokens WHERE expires_at > ?`,
      nowSeconds
    )
    .toArray();
  const rawNextExp = nextRow[0]?.next_exp;
  const nextReplayExpirySeconds =
    typeof rawNextExp === "number" && Number.isFinite(rawNextExp) ? rawNextExp : null;

  return {
    deletedReplay,
    hasMoreExpired,
    nextReplayExpirySeconds
  };
}

/**
 * 16-shard SQLite-backed Durable Object enforcing atomic global cross-UID and
 * cross-endpoint `jti` deduplication for protected endpoints (`image_search`, `image`).
 *
 * - Sharded deterministically by `jtiHash[0]` (`replay-shard:0` .. `replay-shard:f`).
 * - Stores ONLY `(sha256(jti), scope, expires_at)` — never raw JWTs, raw `jti`, or UIDs.
 * - Unifies replay keys globally on `token_id_hash` (`PRIMARY KEY (token_id_hash)`) so a
 *   consumed limited-use token cannot be replayed across UIDs OR across endpoints
 *   (`image_search` <-> `image`), while keeping `UserQuotaDO` daily usage quotas strictly
 *   endpoint-separated.
 * - Automatically migrates legacy `(scope, token_id_hash)` SQLite tables inside `transactionSync`.
 * - Cleans up expired rows in bounded 200-row alarm batches and stops scheduling once empty.
 */
export class ReplayGuardDO {
  private readonly ctx: DurableObjectStateLike;
  private readonly storage: DurableObjectStorageLike;
  private schemaInitialized = false;

  constructor(ctx: DurableObjectStateLike) {
    this.ctx = ctx;
    this.storage = ctx.storage;
  }

  checkAndConsume(rawReq: ReplayCheckRequest): ReplayCheckOutcome {
    const req = validateReplayCheckRequest(rawReq);
    if (!req) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    const nowSeconds = req.nowSeconds ?? Math.floor(Date.now() / 1000);
    if (req.expiresAt <= nowSeconds) {
      return { ok: false, status: 403, error: "app_check_expired" };
    }

    const shouldInitSchema = !this.schemaInitialized;

    try {
      const outcome = this.storage.transactionSync<ReplayCheckOutcome>(() => {
        if (shouldInitSchema) {
          initReplayGuardSchema(this.storage.sql);
        }
        const sql = this.storage.sql;

        const existing = sql
          .exec(
            `SELECT expires_at FROM replay_tokens
             WHERE token_id_hash = ? AND expires_at > ?`,
            req.jtiHash,
            nowSeconds
          )
          .toArray();
        if (existing.length > 0) {
          return {
            ok: false,
            status: 403,
            error: "app_check_replay_detected"
          };
        }

        sql.exec(
          `INSERT OR REPLACE INTO replay_tokens (token_id_hash, scope, expires_at)
           VALUES (?, ?, ?)`,
          req.jtiHash,
          req.scope,
          req.expiresAt
        );

        return { ok: true };
      });

      // Mark schema initialized strictly AFTER transactionSync commits successfully.
      if (shouldInitSchema) {
        this.schemaInitialized = true;
      }

      return outcome;
    } catch {
      return { ok: false, status: 503, error: "replay_guard_unavailable" };
    }
  }

  runBoundedCleanup(
    nowSeconds = Math.floor(Date.now() / 1000),
    batchSize = DEFAULT_REPLAY_CLEANUP_BATCH_SIZE
  ): ReplayCleanupBatchResult {
    const shouldInitSchema = !this.schemaInitialized;
    const result = this.storage.transactionSync(() => {
      if (shouldInitSchema) {
        initReplayGuardSchema(this.storage.sql);
      }
      return cleanupExpiredReplaySync(this.storage.sql, nowSeconds, batchSize);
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
      // Alarm scheduling failure must not fail an already-committed replay check.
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
   * and by local tests needing an explicit `nowSecondsOverride` and batch counts.
   */
  async runScheduledCleanup(
    nowSecondsOverride?: number
  ): Promise<ReplayCleanupBatchResult> {
    const nowSeconds =
      nowSecondsOverride !== undefined && isValidUnixSeconds(nowSecondsOverride)
        ? nowSecondsOverride
        : Math.floor(Date.now() / 1000);
    const nowMs = nowSeconds * 1000;
    const result = this.runBoundedCleanup(nowSeconds);

    if (this.storage.setAlarm) {
      try {
        if (result.hasMoreExpired) {
          await this.storage.setAlarm(nowMs + DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS);
        } else if (result.nextReplayExpirySeconds !== null) {
          const targetMs = Math.max(
            nowMs + DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS,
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

    if (url.pathname === "/check-and-consume-replay") {
      let rawBody: unknown;
      try {
        rawBody = await request.json();
      } catch {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const validated = validateReplayCheckRequest(rawBody);
      if (!validated) {
        return new Response(
          JSON.stringify({ ok: false, status: 400, error: "invalid_request" }),
          { status: 400, headers: { "Content-Type": "application/json" } }
        );
      }

      const result = this.checkAndConsume(validated);
      if (result.ok) {
        const nowSeconds = validated.nowSeconds ?? Math.floor(Date.now() / 1000);
        const nowMs = nowSeconds * 1000;
        const expiryDelayMs = Math.max(
          DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS,
          (validated.expiresAt - nowSeconds + 1) * 1000
        );
        const delayMs = Math.min(DEFAULT_REPLAY_CLEANUP_ALARM_DELAY_MS, expiryDelayMs);
        await this.scheduleAlarmSafely(nowMs, delayMs);
      }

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

const ALLOWED_REPLAY_DO_ERROR_STATUSES = new Set([403, 503]);

/**
 * Enforces global cross-UID App Check `jti` replay protection against the
 * 16-shard `ReplayGuardDO`. Always fails closed (`503`) if the DO binding is
 * missing, throws, or returns an unexpected response.
 */
export async function checkAndConsumeGlobalReplay(
  namespace: DurableObjectNamespaceLike | undefined,
  req: ReplayCheckRequest
): Promise<GlobalReplayCheckOutcome> {
  if (!namespace) {
    return { ok: false, status: 503, error: "replay_guard_unavailable" };
  }

  const validatedReq = validateReplayCheckRequest(req);
  if (!validatedReq) {
    return { ok: false, status: 503, error: "replay_guard_unavailable" };
  }

  try {
    const shardName = getReplayShardName(validatedReq.jtiHash);
    const id = namespace.idFromName(shardName);
    const stub = namespace.get(id);
    const response = await stub.fetch(
      "https://replay-guard-do.internal/check-and-consume-replay",
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(validatedReq)
      }
    );

    const raw: unknown = await response.json();
    if (!isPlainRecord(raw) || typeof raw.ok !== "boolean") {
      return { ok: false, status: 503, error: "replay_guard_unavailable" };
    }

    if (raw.ok === true) {
      if (!response.ok) {
        return { ok: false, status: 503, error: "replay_guard_unavailable" };
      }
      return { ok: true };
    }

    if (
      response.ok ||
      typeof raw.status !== "number" ||
      !ALLOWED_REPLAY_DO_ERROR_STATUSES.has(raw.status) ||
      raw.status !== response.status ||
      typeof raw.error !== "string" ||
      raw.error.length === 0 ||
      raw.error.length > 64
    ) {
      return { ok: false, status: 503, error: "replay_guard_unavailable" };
    }

    return {
      ok: false,
      status: raw.status as 403 | 503,
      error: raw.error
    };
  } catch {
    return { ok: false, status: 503, error: "replay_guard_unavailable" };
  }
}
