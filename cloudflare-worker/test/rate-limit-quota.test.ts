import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import {
  APP_CHECK_HEADER_NAME,
  FIREBASE_APP_CHECK_EXPECTED_AUDIENCE,
  FIREBASE_APP_CHECK_EXPECTED_ISSUER,
  FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
  createAppCheckJwksCacheState,
  type VerifyAppCheckOptions
} from "../src/app-check.ts";
import {
  FIREBASE_EXPECTED_AUDIENCE,
  FIREBASE_EXPECTED_ISSUER,
  createJwksCacheState,
  type VerifyFirebaseAuthOptions
} from "../src/firebase-auth.ts";
import { handleWorkerRequest, ReplayGuardDO as ExportedReplayGuardDO, type Env } from "../src/index.ts";
import {
  MAX_PROXY_BODY_BYTES,
  validateProtectedProxyRequest,
  type RateLimitBinding
} from "../src/rate-limit.ts";
import {
  DEFAULT_REPLAY_CLEANUP_ALARM_DELAY_MS,
  DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS,
  REPLAY_GUARD_SHARD_COUNT,
  ReplayGuardDO,
  checkAndConsumeGlobalReplay,
  getReplayShardIndex,
  getReplayShardName
} from "../src/replay-guard-do.ts";
import {
  DEFAULT_CLEANUP_ALARM_DELAY_MS,
  DEFAULT_DAILY_QUOTA_LIMITS,
  DEFAULT_USAGE_CLEANUP_ALARM_DELAY_MS,
  UserQuotaDO,
  checkAndConsumeDailyQuota,
  resolveDailyQuotaLimits,
  sha256Hex,
  type DurableObjectNamespaceLike,
  type DurableObjectStorageLike,
  type SqlStorageLike
} from "../src/user-quota-do.ts";

const subtle = webcrypto.subtle;

interface TestRsaKeyPair {
  kid: string;
  privateKey: CryptoKey;
  publicJwk: Record<string, unknown>;
}

async function generateTestKeyPair(kid: string): Promise<TestRsaKeyPair> {
  const pair = await subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256"
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = (await subtle.exportKey("jwk", pair.publicKey)) as Record<
    string,
    unknown
  >;
  return {
    kid,
    privateKey: pair.privateKey,
    publicJwk: {
      ...publicJwk,
      kid,
      alg: "RS256",
      use: "sig"
    }
  };
}

function toBase64Url(input: Uint8Array | string): string {
  const bytes =
    typeof input === "string" ? new TextEncoder().encode(input) : input;
  return Buffer.from(bytes)
    .toString("base64")
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

async function signJwt(
  keyPair: TestRsaKeyPair,
  payload: Record<string, unknown>
): Promise<string> {
  const header = { alg: "RS256", typ: "JWT", kid: keyPair.kid };
  const encodedHeader = toBase64Url(JSON.stringify(header));
  const encodedPayload = toBase64Url(JSON.stringify(payload));
  const signingInput = new TextEncoder().encode(
    `${encodedHeader}.${encodedPayload}`
  );
  const sigBuffer = await subtle.sign(
    "RSASSA-PKCS1-v1_5",
    keyPair.privateKey,
    signingInput
  );
  return `${encodedHeader}.${encodedPayload}.${toBase64Url(
    new Uint8Array(sigBuffer)
  )}`;
}

function buildAuthPayload(nowSec: number, uid: string): Record<string, unknown> {
  return {
    iss: FIREBASE_EXPECTED_ISSUER,
    aud: FIREBASE_EXPECTED_AUDIENCE,
    auth_time: nowSec - 60,
    user_id: uid,
    sub: uid,
    iat: nowSec - 30,
    exp: nowSec + 3600,
    email_verified: true,
    firebase: { sign_in_provider: "google.com" }
  };
}

function buildAppCheckPayload(
  nowSec: number,
  jti?: string
): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    iss: FIREBASE_APP_CHECK_EXPECTED_ISSUER,
    aud: [
      FIREBASE_APP_CHECK_EXPECTED_AUDIENCE,
      "projects/gen-lang-client-0640735706"
    ],
    sub: FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
    iat: nowSec - 30,
    exp: nowSec + 3600
  };
  if (jti !== undefined) {
    payload.jti = jti;
  }
  return payload;
}

function createStaticJwksFetch(jwk: Record<string, unknown>, onFetch?: () => void): typeof fetch {
  return (async () => {
    onFetch?.();
    return new Response(JSON.stringify({ keys: [jwk] }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "public, max-age=3600"
      }
    });
  }) as typeof fetch;
}

interface SqliteDoHarness {
  readonly namespace: DurableObjectNamespaceLike;
  readonly getInstance: (uid: string) => UserQuotaDO | undefined;
  readonly getDb: (uid: string) => DatabaseSync | undefined;
  readonly idFromNameCalls: string[];
}

function createSqliteQuotaNamespace(): SqliteDoHarness {
  const instances = new Map<
    string,
    { db: DatabaseSync; doInstance: UserQuotaDO }
  >();
  const idFromNameCalls: string[] = [];

  function getOrCreate(uid: string): { db: DatabaseSync; doInstance: UserQuotaDO } {
    const existing = instances.get(uid);
    if (existing) {
      return existing;
    }

    const db = new DatabaseSync(":memory:");
    let alarmMs: number | null = null;
    let inTx = false;

    const sql: SqlStorageLike = {
      exec(query: string, ...bindings: unknown[]) {
        const trimmed = query.trim();
        const stmt = db.prepare(trimmed);
        const normalizedParams = bindings.map((v) =>
          v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
        );
        if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
          const rows = stmt.all(...normalizedParams) as Array<
            Record<string, unknown>
          >;
          return { toArray: () => rows };
        }
        stmt.run(...normalizedParams);
        return { toArray: () => [] };
      }
    };

    const storage: DurableObjectStorageLike = {
      sql,
      transactionSync<T>(closure: () => T): T {
        if (inTx) {
          return closure();
        }
        inTx = true;
        db.exec("BEGIN IMMEDIATE");
        try {
          const result = closure();
          db.exec("COMMIT");
          return result;
        } catch (err) {
          try {
            db.exec("ROLLBACK");
          } catch {
            // Ignore rollback errors
          }
          throw err;
        } finally {
          inTx = false;
        }
      },
      async getAlarm() {
        return alarmMs;
      },
      async setAlarm(scheduledTime: number | Date) {
        alarmMs =
          scheduledTime instanceof Date ? scheduledTime.getTime() : scheduledTime;
      }
    };

    const doInstance = new UserQuotaDO({ storage });
    const entry = { db, doInstance };
    instances.set(uid, entry);
    return entry;
  }

  const namespace: DurableObjectNamespaceLike = {
    idFromName(name: string) {
      idFromNameCalls.push(name);
      return name;
    },
    get(id: unknown) {
      const uid = String(id);
      const { doInstance } = getOrCreate(uid);
      return {
        fetch(input: RequestInfo | URL, init?: RequestInit) {
          return doInstance.fetch(new Request(input, init));
        }
      };
    }
  };

  return {
    namespace,
    getInstance: (uid: string) => instances.get(uid)?.doInstance,
    getDb: (uid: string) => instances.get(uid)?.db,
    idFromNameCalls
  };
}

interface SqliteReplayGuardHarness {
  readonly namespace: DurableObjectNamespaceLike;
  readonly getInstance: (shardName: string) => ReplayGuardDO | undefined;
  readonly getDb: (shardName: string) => DatabaseSync | undefined;
  readonly getAlarmMs: (shardName: string) => number | null;
  readonly idFromNameCalls: string[];
  readonly shardNames: () => string[];
}

function createSqliteReplayGuardNamespace(): SqliteReplayGuardHarness {
  const instances = new Map<
    string,
    { db: DatabaseSync; doInstance: ReplayGuardDO; getAlarmMs: () => number | null }
  >();
  const idFromNameCalls: string[] = [];

  function getOrCreate(shardName: string) {
    const existing = instances.get(shardName);
    if (existing) {
      return existing;
    }

    const db = new DatabaseSync(":memory:");
    let alarmMs: number | null = null;
    let inTx = false;

    const sql: SqlStorageLike = {
      exec(query: string, ...bindings: unknown[]) {
        const trimmed = query.trim();
        const stmt = db.prepare(trimmed);
        const normalizedParams = bindings.map((v) =>
          v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
        );
        if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
          const rows = stmt.all(...normalizedParams) as Array<Record<string, unknown>>;
          return { toArray: () => rows };
        }
        stmt.run(...normalizedParams);
        return { toArray: () => [] };
      }
    };

    const storage: DurableObjectStorageLike = {
      sql,
      transactionSync<T>(closure: () => T): T {
        if (inTx) {
          return closure();
        }
        inTx = true;
        db.exec("BEGIN IMMEDIATE");
        try {
          const result = closure();
          db.exec("COMMIT");
          return result;
        } catch (err) {
          try {
            db.exec("ROLLBACK");
          } catch {
            // Ignore rollback errors
          }
          throw err;
        } finally {
          inTx = false;
        }
      },
      async getAlarm() {
        return alarmMs;
      },
      async setAlarm(scheduledTime: number | Date) {
        alarmMs =
          scheduledTime instanceof Date ? scheduledTime.getTime() : scheduledTime;
      }
    };

    const doInstance = new ReplayGuardDO({ storage });
    const entry = { db, doInstance, getAlarmMs: () => alarmMs };
    instances.set(shardName, entry);
    return entry;
  }

  const namespace: DurableObjectNamespaceLike = {
    idFromName(name: string) {
      idFromNameCalls.push(name);
      return name;
    },
    get(id: unknown) {
      const shardName = String(id);
      const { doInstance } = getOrCreate(shardName);
      return {
        fetch(input: RequestInfo | URL, init?: RequestInit) {
          return doInstance.fetch(new Request(input, init));
        }
      };
    }
  };

  return {
    namespace,
    getInstance: (shardName: string) => instances.get(shardName)?.doInstance,
    getDb: (shardName: string) => instances.get(shardName)?.db,
    getAlarmMs: (shardName: string) => instances.get(shardName)?.getAlarmMs() ?? null,
    idFromNameCalls,
    shardNames: () => Array.from(instances.keys())
  };
}

function createWindowRateLimiter(
  limitPerKey: number,
  recordedKeys?: string[]
): RateLimitBinding {
  const counts = new Map<string, number>();
  return {
    async limit({ key }) {
      recordedKeys?.push(key);
      const next = (counts.get(key) ?? 0) + 1;
      counts.set(key, next);
      return { success: next <= limitPerKey };
    }
  };
}

async function createAuthFixtures(nowSec: number, onAuthFetch?: () => void, onAcFetch?: () => void) {
  const authKey = await generateTestKeyPair("p4-auth-1");
  const appCheckKey = await generateTestKeyPair("p4-ac-1");

  const authOpts: VerifyFirebaseAuthOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createJwksCacheState(),
    fetchFn: createStaticJwksFetch(authKey.publicJwk, onAuthFetch)
  };
  const appCheckOpts: VerifyAppCheckOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createAppCheckJwksCacheState(),
    fetchFn: createStaticJwksFetch(appCheckKey.publicJwk, onAcFetch)
  };

  return {
    authOpts,
    appCheckOpts,
    signUser: (uid: string) => signJwt(authKey, buildAuthPayload(nowSec, uid)),
    signAppCheck: (jti?: string) =>
      signJwt(appCheckKey, buildAppCheckPayload(nowSec, jti))
  };
}

test("1. Method guards allow POST on /v1/proxy/* and keep /health public GET-only", async () => {
  const healthGet = await handleWorkerRequest(
    new Request("https://worker.local/health", { method: "GET" })
  );
  assert.equal(healthGet.status, 200);

  const healthPost = await handleWorkerRequest(
    new Request("https://worker.local/health", { method: "POST" })
  );
  assert.equal(healthPost.status, 405);
  assert.equal(healthPost.headers.get("Allow"), "GET");

  let ipLimiterCalled = false;
  const env: Env = {
    IP_BURST_LIMITER: {
      limit: async () => {
        ipLimiterCalled = true;
        return { success: true };
      }
    }
  };

  for (const method of ["GET", "PUT", "DELETE", "PATCH"]) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", { method }),
      { env }
    );
    assert.equal(res.status, 405);
    assert.equal(res.headers.get("Allow"), "POST");
    assert.deepEqual(await res.json(), { error: "method_not_allowed" });
  }
  assert.equal(ipLimiterCalled, false);
});

test("2. Content-Type, Origin, malformed JSON, and non-object JSON guards fail before rate limiters or Auth", async () => {
  let ipLimiterCalled = false;
  const env: Env = {
    IP_BURST_LIMITER: {
      limit: async () => {
        ipLimiterCalled = true;
        return { success: true };
      }
    }
  };

  // Unexpected Origin -> 403
  const badOrigin = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Origin: "https://attacker.example",
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.10"
      },
      body: JSON.stringify({ query: "hello" })
    }),
    { env }
  );
  assert.equal(badOrigin.status, 403);
  assert.deepEqual(await badOrigin.json(), { error: "origin_not_allowed" });

  // Missing or wrong Content-Type -> 415
  for (const ct of [null, "text/plain", "multipart/form-data"]) {
    const headers: Record<string, string> = { "CF-Connecting-IP": "198.51.100.10" };
    if (ct) headers["Content-Type"] = ct;
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers,
        body: "{}"
      }),
      { env }
    );
    assert.equal(res.status, 415);
    assert.deepEqual(await res.json(), { error: "unsupported_media_type" });
  }

  // Malformed, empty, array, or scalar JSON -> 400
  for (const rawBody of ["", "{broken", "[]", "123", '"hello"']) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: {
          "Content-Type": "application/json; charset=utf-8",
          "CF-Connecting-IP": "198.51.100.10"
        },
        body: rawBody
      }),
      { env }
    );
    assert.equal(res.status, 400);
    assert.deepEqual(await res.json(), { error: "invalid_json" });
  }

  assert.equal(ipLimiterCalled, false);
});

test("3. Strict 8 KB limit enforces both declared Content-Length and streamed chunked body size", async () => {
  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100)
  };

  // Declared Content-Length > 8192 -> 413
  const declaredTooLarge = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Content-Length": String(MAX_PROXY_BODY_BYTES + 1),
        "CF-Connecting-IP": "198.51.100.10"
      },
      body: JSON.stringify({ q: "ok" })
    }),
    { env }
  );
  assert.equal(declaredTooLarge.status, 413);
  assert.deepEqual(await declaredTooLarge.json(), { error: "payload_too_large" });

  // Invalid negative/non-numeric Content-Length -> 400
  const invalidLength = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Content-Length": "-5",
        "CF-Connecting-IP": "198.51.100.10"
      },
      body: JSON.stringify({ q: "ok" })
    }),
    { env }
  );
  assert.equal(invalidLength.status, 400);

  // Streamed chunked body WITHOUT Content-Length exceeding 8192 bytes -> 413
  const oversizedStream = new ReadableStream<Uint8Array>({
    start(controller) {
      const encoder = new TextEncoder();
      controller.enqueue(encoder.encode('{"q":"'));
      controller.enqueue(new Uint8Array(MAX_PROXY_BODY_BYTES).fill(0x61));
      controller.enqueue(encoder.encode('"}'));
      controller.close();
    }
  });
  const streamedReq = new Request("https://worker.local/v1/proxy/search", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "CF-Connecting-IP": "198.51.100.10"
    },
    body: oversizedStream,
    duplex: "half"
  } as RequestInit);
  const streamedTooLarge = await handleWorkerRequest(streamedReq, { env });
  assert.equal(streamedTooLarge.status, 413);
  assert.deepEqual(await streamedTooLarge.json(), { error: "payload_too_large" });

  // Exact 8192-byte JSON body passes guard and reaches Auth (401 because no Bearer token)
  const prefix = '{"q":"';
  const suffix = '"}';
  const exactPayload =
    prefix + "a".repeat(MAX_PROXY_BODY_BYTES - prefix.length - suffix.length) + suffix;
  assert.equal(new TextEncoder().encode(exactPayload).byteLength, MAX_PROXY_BODY_BYTES);
  const exactRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.10"
      },
      body: exactPayload
    }),
    { env }
  );
  assert.equal(exactRes.status, 401);
});

test("4. IP burst rate limiting trusts CF-Connecting-IP only, fails closed, and runs before Auth", async () => {
  const nowSec = 1_766_000_000;
  let authFetched = false;
  const fixtures = await createAuthFixtures(nowSec, () => {
    authFetched = true;
  });

  // Missing CF-Connecting-IP (even with X-Forwarded-For / query / body ip) -> 403
  const missingIp = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search?ip=203.0.113.5", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Forwarded-For": "203.0.113.5"
      },
      body: JSON.stringify({ ip: "203.0.113.5" })
    }),
    {
      env: { IP_BURST_LIMITER: createWindowRateLimiter(5) },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts
    }
  );
  assert.equal(missingIp.status, 403);
  assert.equal(authFetched, false);

  // Missing IP_BURST_LIMITER binding -> fail closed 503
  const missingBinding = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.22"
      },
      body: JSON.stringify({ q: "test" })
    }),
    { env: {}, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts }
  );
  assert.equal(missingBinding.status, 503);
  assert.deepEqual(await missingBinding.json(), { error: "rate_limit_unavailable" });

  // Throwing IP_BURST_LIMITER -> fail closed 503
  const throwingBinding = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.22"
      },
      body: JSON.stringify({ q: "test" })
    }),
    {
      env: {
        IP_BURST_LIMITER: {
          limit: async () => {
            throw new Error("edge limiter down");
          }
        }
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts
    }
  );
  assert.equal(throwingBinding.status, 503);

  // IP burst exceeded -> 429 + Retry-After before Auth
  const recordedIpKeys: string[] = [];
  const ipLimitedEnv: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(2, recordedIpKeys)
  };
  for (let i = 0; i < 3; i++) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search?ip=8.8.8.8", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "CF-Connecting-IP": "2001:db8::42",
          "X-Forwarded-For": "8.8.8.8"
        },
        body: JSON.stringify({ ip: "8.8.8.8" })
      }),
      {
        env: ipLimitedEnv,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts
      }
    );
    if (i < 2) {
      assert.equal(res.status, 401); // Passed IP limit, hit Auth
    } else {
      assert.equal(res.status, 429);
      assert.equal(res.headers.get("Retry-After"), "60");
      const text = await res.text();
      assert.equal(text.includes("2001:db8::42"), false);
    }
  }
  assert.deepEqual(recordedIpKeys, [
    "ip:2001:db8::42",
    "ip:2001:db8::42",
    "ip:2001:db8::42"
  ]);
});

test("5. Execution ordering enforces Auth -> App Check -> UID Burst -> UserQuotaDO, ignoring client UID headers", async () => {
  const nowSec = 1_766_000_000;
  let acFetchCount = 0;
  const fixtures = await createAuthFixtures(nowSec, undefined, () => {
    acFetchCount += 1;
  });
  const authJwt = await fixtures.signUser("verified_uid_order");
  const appCheckJwt = await fixtures.signAppCheck();

  const uidKeys: string[] = [];
  const harness = createSqliteQuotaNamespace();

  // Bad Auth + valid App Check -> 401 before App Check, UID limiter, or DO
  const badAuthRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: "Bearer malformed.jwt.here",
        [APP_CHECK_HEADER_NAME]: appCheckJwt,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.30"
      },
      body: JSON.stringify({ query: "hello" })
    }),
    {
      env: {
        IP_BURST_LIMITER: createWindowRateLimiter(10),
        UID_BURST_LIMITER: createWindowRateLimiter(10, uidKeys),
        USER_QUOTA_DO: harness.namespace
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts
    }
  );
  assert.equal(badAuthRes.status, 401);
  assert.equal(acFetchCount, 0);
  assert.equal(uidKeys.length, 0);
  assert.equal(harness.idFromNameCalls.length, 0);

  // Valid Auth + missing App Check -> 403 before UID limiter or DO
  const badAcRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.30"
      },
      body: JSON.stringify({ query: "hello" })
    }),
    {
      env: {
        IP_BURST_LIMITER: createWindowRateLimiter(10),
        UID_BURST_LIMITER: createWindowRateLimiter(10, uidKeys),
        USER_QUOTA_DO: harness.namespace
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts
    }
  );
  assert.equal(badAcRes.status, 403);
  assert.equal(uidKeys.length, 0);
  assert.equal(harness.idFromNameCalls.length, 0);

  // Valid Auth + valid App Check + UID burst exceeded -> 429 before DO, keyed only by verified UID
  const uidLimitedEnv: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(10),
    UID_BURST_LIMITER: createWindowRateLimiter(1, uidKeys),
    USER_QUOTA_DO: harness.namespace,
    EXA_API_KEY: "exa_test_order_key"
  };
  const okSearchFetch = (async () =>
    new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    })) as typeof fetch;
  const firstOk = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search?uid=spoofed", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        [APP_CHECK_HEADER_NAME]: appCheckJwt,
        "X-User-Id": "spoofed_header_uid",
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.30"
      },
      body: JSON.stringify({ query: "first" })
    }),
    {
      env: uidLimitedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: okSearchFetch
    }
  );
  assert.equal(firstOk.status, 200);
  assert.equal(harness.idFromNameCalls.length, 1);

  const secondUidLimited = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search?uid=other_spoof", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        [APP_CHECK_HEADER_NAME]: appCheckJwt,
        "X-User-Id": "other_spoof",
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.31"
      },
      body: JSON.stringify({ query: "second" })
    }),
    {
      env: uidLimitedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(secondUidLimited.status, 429);
  assert.equal(secondUidLimited.headers.get("Retry-After"), "60");
  assert.deepEqual(uidKeys, ["uid:verified_uid_order", "uid:verified_uid_order"]);
  assert.equal(harness.idFromNameCalls.length, 1);
  const limitedText = await secondUidLimited.text();
  assert.equal(limitedText.includes("verified_uid_order"), false);
});

test("6. SQLite UserQuotaDO enforces per-UID isolation, separate endpoint counters, and UTC midnight reset", async () => {
  const nowDay1 = Math.floor(Date.UTC(2025, 11, 18, 23, 59, 50) / 1000);
  const nowDay2 = Math.floor(Date.UTC(2025, 11, 19, 0, 0, 5) / 1000);

  const fixtures = await createAuthFixtures(nowDay1);
  const tokenUserA = await fixtures.signUser("uid_quota_alpha");
  const tokenUserB = await fixtures.signUser("uid_quota_beta");
  const appCheckToken = await fixtures.signAppCheck();
  const imgAppCheckToken = await fixtures.signAppCheck("quota-test-img-jti-1");

  const harness = createSqliteQuotaNamespace();
  const replayHarness = createSqliteReplayGuardNamespace();
  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: harness.namespace,
    REPLAY_GUARD_DO: replayHarness.namespace,
    DAILY_QUOTA_SEARCH: "2",
    DAILY_QUOTA_IMAGE: "1",
    EXA_API_KEY: "exa_test_quota_key",
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
  };
  const mockProviderFetch = (async (input: RequestInfo | URL) => {
    const u = String(input);
    if (u.startsWith("https://commons.wikimedia.org/")) {
      return new Response(JSON.stringify({ query: { pages: [] } }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    }
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  async function callProxy(
    path: "/v1/proxy/search" | "/v1/proxy/image-search",
    authToken: string,
    atSec: number,
    acToken = appCheckToken
  ) {
    return handleWorkerRequest(
      new Request(`https://worker.local${path}`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authToken}`,
          [APP_CHECK_HEADER_NAME]: acToken,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.50"
        },
        body: JSON.stringify({ query: "alpha" })
      }),
      {
        env,
        auth: { ...fixtures.authOpts, nowSeconds: atSec },
        appCheck: { ...fixtures.appCheckOpts, nowSeconds: atSec },
        nowSeconds: atSec,
        providerFetchFn: mockProviderFetch
      }
    );
  }

  // User A uses 2/2 search quota
  const a1 = await callProxy("/v1/proxy/search", tokenUserA, nowDay1);
  assert.equal(a1.status, 200);
  assert.equal(a1.headers.get("X-Alpha-Remaining-Quota"), "1");

  const a2 = await callProxy("/v1/proxy/search", tokenUserA, nowDay1);
  assert.equal(a2.status, 200);
  assert.equal(a2.headers.get("X-Alpha-Remaining-Quota"), "0");

  // 3rd search fails with 429 + Retry-After until next UTC day (approx 10s, min 60)
  const a3 = await callProxy("/v1/proxy/search", tokenUserA, nowDay1);
  assert.equal(a3.status, 429);
  assert.equal(Number(a3.headers.get("Retry-After")) >= 60, true);
  const a3Json = (await a3.json()) as { error: string };
  assert.equal(a3Json.error, "daily_quota_exceeded");

  // Over-quota search did NOT affect User A's image quota
  const aImg1 = await callProxy("/v1/proxy/image-search", tokenUserA, nowDay1, imgAppCheckToken);
  assert.equal(aImg1.status, 200);
  assert.equal(aImg1.headers.get("X-Alpha-Remaining-Quota"), "0");

  // User B remains completely isolated with full quota
  const b1 = await callProxy("/v1/proxy/search", tokenUserB, nowDay1);
  assert.equal(b1.status, 200);
  assert.equal(b1.headers.get("X-Alpha-Remaining-Quota"), "1");

  // Confirm SQLite counts for User A: search=2, image_search=1, image=0 (separate keys)
  const dbA = harness.getDb("uid_quota_alpha");
  assert.ok(dbA);
  const countRow = dbA
    .prepare(
      `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`
    )
    .get("2025-12-18", "search") as { request_count: number };
  assert.equal(countRow.request_count, 2);
  const imgSearchRow = dbA
    .prepare(
      `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`
    )
    .get("2025-12-18", "image_search") as { request_count: number };
  assert.equal(imgSearchRow.request_count, 1);
  const imgGenRow = dbA
    .prepare(
      `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`
    )
    .get("2025-12-18", "image") as { request_count: number } | undefined;
  assert.equal(imgGenRow, undefined);

  // Advance clock across 00:00:00 UTC -> new UTC day resets quota cleanly
  const aDay2 = await callProxy("/v1/proxy/search", tokenUserA, nowDay2);
  assert.equal(aDay2.status, 200);
  assert.equal(aDay2.headers.get("X-Alpha-Remaining-Quota"), "1");
});

test("7. Concurrent requests cannot exceed daily quota and DO/UID failures fail closed with 503", async () => {
  const nowSec = 1_766_000_000;
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_concurrent");
  const appCheckToken = await fixtures.signAppCheck();
  const harness = createSqliteQuotaNamespace();

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: harness.namespace,
    DAILY_QUOTA_SEARCH: "3",
    EXA_API_KEY: "exa_test_concurrent_key"
  };
  const okSearchFetch = (async () =>
    new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    })) as typeof fetch;

  const responses = await Promise.all(
    Array.from({ length: 10 }, (_, idx) =>
      handleWorkerRequest(
        new Request("https://worker.local/v1/proxy/search", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${authToken}`,
            [APP_CHECK_HEADER_NAME]: appCheckToken,
            "Content-Type": "application/json",
            "CF-Connecting-IP": "198.51.100.77"
          },
          body: JSON.stringify({ query: `search-${idx}` })
        }),
        {
          env,
          auth: fixtures.authOpts,
          appCheck: fixtures.appCheckOpts,
          nowSeconds: nowSec,
          providerFetchFn: okSearchFetch
        }
      )
    )
  );

  const okCount = responses.filter((r) => r.status === 200).length;
  const limitedCount = responses.filter((r) => r.status === 429).length;
  assert.equal(okCount, 3);
  assert.equal(limitedCount, 7);

  // Missing UID_BURST_LIMITER -> 503 fail-closed
  const missingUidLimiter = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: appCheckToken,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77"
      },
      body: JSON.stringify({ query: "x" })
    }),
    {
      env: {
        IP_BURST_LIMITER: createWindowRateLimiter(100),
        USER_QUOTA_DO: harness.namespace,
        EXA_API_KEY: "exa_test_concurrent_key"
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(missingUidLimiter.status, 503);

  // Missing USER_QUOTA_DO -> 503 fail-closed
  const missingDo = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: appCheckToken,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77"
      },
      body: JSON.stringify({ query: "x" })
    }),
    {
      env: {
        IP_BURST_LIMITER: createWindowRateLimiter(100),
        UID_BURST_LIMITER: createWindowRateLimiter(100),
        EXA_API_KEY: "exa_test_concurrent_key"
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(missingDo.status, 503);
  assert.deepEqual(await missingDo.json(), { error: "quota_unavailable" });

  // Throwing USER_QUOTA_DO -> 503 fail-closed
  const throwingDo = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: appCheckToken,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.77"
      },
      body: JSON.stringify({ query: "x" })
    }),
    {
      env: {
        IP_BURST_LIMITER: createWindowRateLimiter(100),
        UID_BURST_LIMITER: createWindowRateLimiter(100),
        EXA_API_KEY: "exa_test_concurrent_key",
        USER_QUOTA_DO: {
          idFromName: (name: string) => name,
          get: () => ({
            fetch: async () => {
              throw new Error("DO storage exception");
            }
          })
        }
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(throwingDo.status, 503);
});

test("8. Image-search blocks replayed App Check jti in sharded ReplayGuardDO without leaking tokens and prunes expired rows", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_replay_user");
  const limitedUseAc = await fixtures.signAppCheck("raw-jti-secret-value-1");
  const expectedJtiHash = await sha256Hex("raw-jti-secret-value-1");
  const expectedShardName = getReplayShardName(expectedJtiHash);
  const harness = createSqliteQuotaNamespace();
  const replayHarness = createSqliteReplayGuardNamespace();

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: harness.namespace,
    REPLAY_GUARD_DO: replayHarness.namespace,
    DAILY_QUOTA_IMAGE_SEARCH: "5",
    DAILY_QUOTA_IMAGE: "5",
    DAILY_QUOTA_SEARCH: "5",
    EXA_API_KEY: "exa_test_replay_key",
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
  };
  const replayMockFetch = (async (input: RequestInfo | URL) => {
    const u = String(input);
    if (u.startsWith("https://commons.wikimedia.org/")) {
      return new Response(JSON.stringify({ query: { pages: [] } }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    }
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  // Standard search allows reusing cached App Check token (with or without jti)
  const search1 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: limitedUseAc,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88"
      },
      body: JSON.stringify({ query: "one" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: replayMockFetch }
  );
  const search2 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: limitedUseAc,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88"
      },
      body: JSON.stringify({ query: "two" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: replayMockFetch }
  );
  assert.equal(search1.status, 200);
  assert.equal(search2.status, 200);

  // Active image-search endpoint records hashed jti once in ReplayGuardDO and blocks second reuse with 403
  const img1 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: limitedUseAc,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88"
      },
      body: JSON.stringify({ query: "mountain" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: replayMockFetch }
  );
  assert.equal(img1.status, 200);
  assert.equal(img1.headers.get("X-Alpha-Remaining-Quota"), "4");

  const imgReplay = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: limitedUseAc,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.88"
      },
      body: JSON.stringify({ query: "mountain" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: replayMockFetch }
  );
  assert.equal(imgReplay.status, 403);
  const replayBody = await imgReplay.text();
  assert.equal(replayBody.includes("app_check_replay_detected"), true);
  assert.equal(replayBody.includes("raw-jti-secret-value-1"), false);
  assert.equal(replayBody.includes("uid_replay_user"), false);
  assert.equal(replayBody.includes(authToken), false);
  assert.equal(replayBody.includes(limitedUseAc), false);

  // Verify ReplayGuardDO shard only stores hashed jti (never raw jti) under scope "image_search"
  const replayDb = replayHarness.getDb(expectedShardName);
  const replayDo = replayHarness.getInstance(expectedShardName);
  assert.ok(replayDb);
  assert.ok(replayDo);

  const replayRows = replayDb
    .prepare(`SELECT scope, token_id_hash, expires_at FROM replay_tokens`)
    .all() as Array<{ scope: string; token_id_hash: string; expires_at: number }>;
  assert.equal(replayRows.length, 1);
  assert.equal(replayRows[0].scope, "image_search");
  assert.equal(replayRows[0].token_id_hash, expectedJtiHash);
  assert.equal(replayRows[0].token_id_hash.includes("raw-jti-secret-value-1"), false);

  // Insert an expired replay row in ReplayGuardDO shard and an old daily_usage row in UserQuotaDO
  replayDb.prepare(
    `INSERT INTO replay_tokens (scope, token_id_hash, expires_at) VALUES (?, ?, ?)`
  ).run("image_search", "expired-hash-row", nowSec - 10);

  const replayCleanup = replayDo.runBoundedCleanup(nowSec);
  assert.equal(replayCleanup.deletedReplay, 1);
  assert.equal(replayCleanup.hasMoreExpired, false);
  assert.equal(replayCleanup.nextReplayExpirySeconds, nowSec + 3600);

  const remainingReplay = replayDb
    .prepare(`SELECT token_id_hash FROM replay_tokens`)
    .all() as Array<{ token_id_hash: string }>;
  assert.equal(remainingReplay.length, 1);
  assert.equal(remainingReplay[0].token_id_hash, expectedJtiHash);

  const db = harness.getDb("uid_replay_user");
  const doInstance = harness.getInstance("uid_replay_user");
  assert.ok(db);
  assert.ok(doInstance);
  db.prepare(
    `INSERT INTO daily_usage (utc_date, endpoint, request_count, updated_at) VALUES (?, ?, ?, ?)`
  ).run("2025-12-01", "search", 10, nowSec - 17 * 86_400);

  const quotaCleanup = doInstance.runBoundedCleanup(nowSec);
  assert.equal(quotaCleanup.deletedUsage, 1);
  assert.equal(quotaCleanup.deletedDebits, 0);

  // Current day's image_search count stays at 1 (replay did not increment) and image stays 0
  const currentImgSearchUsage = db
    .prepare(`SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`)
    .get("2025-12-18", "image_search") as { request_count: number };
  assert.equal(currentImgSearchUsage.request_count, 1);
  const currentImgGenUsage = db
    .prepare(`SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`)
    .get("2025-12-18", "image");
  assert.equal(currentImgGenUsage, undefined);
});

test("9. Schema rollback latch fix allows safe retry after a failed first transaction", async () => {
  const db = new DatabaseSync(":memory:");
  let shouldFailOnce = true;

  const sql: SqlStorageLike = {
    exec(query: string, ...bindings: unknown[]) {
      const trimmed = query.trim();
      const stmt = db.prepare(trimmed);
      const normalized = bindings.map((v) =>
        v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
      );
      if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
        return { toArray: () => stmt.all(...normalized) as Array<Record<string, unknown>> };
      }
      stmt.run(...normalized);
      return { toArray: () => [] };
    }
  };

  const storage: DurableObjectStorageLike = {
    sql,
    transactionSync<T>(closure: () => T): T {
      db.exec("BEGIN IMMEDIATE");
      try {
        const result = closure();
        if (shouldFailOnce) {
          shouldFailOnce = false;
          throw new Error("Simulated mid-transaction failure before commit");
        }
        db.exec("COMMIT");
        return result;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    }
  };

  const doInstance = new UserQuotaDO({ storage });
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 10, 0, 0) / 1000);

  // First call initializes DDL inside transaction, then fails before commit -> 503
  const failedAttempt = doInstance.checkAndConsume({
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec
  });
  assert.deepEqual(failedAttempt, {
    ok: false,
    status: 503,
    error: "quota_unavailable"
  });

  // Verify SQLite rolled back DDL (tables do not exist yet)
  const tablesAfterRollback = db
    .prepare(`SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'daily_usage'`)
    .all();
  assert.equal(tablesAfterRollback.length, 0);

  // Second call MUST retry schema initialization and succeed cleanly
  const retryAttempt = doInstance.checkAndConsume({
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec
  });
  assert.equal(retryAttempt.ok, true);
  if (retryAttempt.ok) {
    assert.equal(retryAttempt.remaining, 19);
  }
});

test("10. Direct alarm() cleanup handles >200 expired rows, exact counts, empty stop, search-only alarm, waitUntil, and alarm errors", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const db = new DatabaseSync(":memory:");
  const scheduledAlarms: number[] = [];
  let alarmMs: number | null = null;
  let waitUntilCalls = 0;
  let throwOnSetAlarm = false;

  const sql: SqlStorageLike = {
    exec(query: string, ...bindings: unknown[]) {
      const trimmed = query.trim();
      const stmt = db.prepare(trimmed);
      const normalized = bindings.map((v) =>
        v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
      );
      if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
        return { toArray: () => stmt.all(...normalized) as Array<Record<string, unknown>> };
      }
      stmt.run(...normalized);
      return { toArray: () => [] };
    }
  };

  const storage: DurableObjectStorageLike = {
    sql,
    transactionSync<T>(closure: () => T): T {
      db.exec("BEGIN IMMEDIATE");
      try {
        const result = closure();
        db.exec("COMMIT");
        return result;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    },
    async getAlarm() {
      return alarmMs;
    },
    async setAlarm(time: number | Date) {
      if (throwOnSetAlarm) {
        throw new Error("Alarm storage temporarily down");
      }
      const ms = time instanceof Date ? time.getTime() : time;
      alarmMs = ms;
      scheduledAlarms.push(ms);
    }
  };

  const waited: Promise<unknown>[] = [];
  const doInstance = new UserQuotaDO({
    storage,
    waitUntil(promise: Promise<unknown>) {
      waitUntilCalls += 1;
      waited.push(promise);
    }
  });

  // Search-only request via fetch() schedules 24h cleanup alarm using waitUntil
  const searchResp = await doInstance.fetch(
    new Request("https://quota-do.internal/check-and-consume", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ endpoint: "search", limit: 20, nowSeconds: nowSec })
    })
  );
  assert.equal(searchResp.status, 200);
  await Promise.all(waited);
  assert.equal(waitUntilCalls, 1);
  assert.equal(alarmMs, nowSec * 1000 + DEFAULT_USAGE_CLEANUP_ALARM_DELAY_MS);

  // Alarm scheduling failure must not fail committed quota debit
  alarmMs = null;
  throwOnSetAlarm = true;
  const searchRespWithAlarmError = await doInstance.fetch(
    new Request("https://quota-do.internal/check-and-consume", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ endpoint: "search", limit: 20, nowSeconds: nowSec })
    })
  );
  assert.equal(searchRespWithAlarmError.status, 200);
  await Promise.all(waited);
  throwOnSetAlarm = false;

  // Seed 250 expired replay_tokens + 205 old daily_usage rows (> 7 days) + 10 expired quota_debits
  const insReplay = db.prepare(
    `INSERT INTO replay_tokens (token_id_hash, endpoint, expires_at) VALUES (?, ?, ?)`
  );
  for (let i = 0; i < 250; i++) {
    insReplay.run(`expired_${i}`, "image", nowSec - 60);
  }
  const insUsage = db.prepare(
    `INSERT INTO daily_usage (utc_date, endpoint, request_count, updated_at) VALUES (?, ?, ?, ?)`
  );
  for (let i = 0; i < 205; i++) {
    const oldDay = new Date((nowSec - (10 + i) * 86_400) * 1000)
      .toISOString()
      .slice(0, 10);
    insUsage.run(oldDay, "search", 1, nowSec - (10 + i) * 86_400);
  }
  const insDebit = db.prepare(
    `INSERT INTO quota_debits (debit_id, utc_date, endpoint, status, expires_at) VALUES (?, ?, ?, ?, ?)`
  );
  for (let i = 0; i < 10; i++) {
    insDebit.run(`old_debit_${i}`, "2025-12-01", "search", "debited", nowSec - 10);
  }

  // First direct cleanup batch deletes at most 200 per table and reschedules continuation
  const alarmsBeforeBatch1 = scheduledAlarms.length;
  const batch1 = await doInstance.runScheduledCleanup(nowSec);
  assert.equal(batch1.deletedReplay, 200);
  assert.equal(batch1.deletedUsage, 200);
  assert.equal(batch1.deletedDebits, 10);
  assert.equal(batch1.hasMoreExpired, true);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch1 + 1);

  // Second direct cleanup deletes remaining 50 replay + 5 usage and stops rescheduling (no future rows)
  const alarmsBeforeBatch2 = scheduledAlarms.length;
  const batch2 = await doInstance.runScheduledCleanup(nowSec);
  assert.equal(batch2.deletedReplay, 50);
  assert.equal(batch2.deletedUsage, 5);
  assert.equal(batch2.deletedDebits, 0);
  assert.equal(batch2.hasMoreExpired, false);
  assert.equal(batch2.nextReplayExpirySeconds, null);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch2);

  // Empty cleanup performs zero deletions and does NOT reschedule alarm endlessly
  const emptyRun = await doInstance.runScheduledCleanup(nowSec);
  assert.equal(emptyRun.deletedReplay, 0);
  assert.equal(emptyRun.deletedUsage, 0);
  assert.equal(emptyRun.deletedDebits, 0);
  assert.equal(emptyRun.hasMoreExpired, false);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch2);

  // Cloudflare runtime alarm(alarmInfo) entrypoint accepts standard alarmInfo object safely
  await doInstance.alarm({ retryCount: 1, isRetry: true });
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch2);

  // Image request with hashed jti schedules 1h alarm delay when unset
  alarmMs = null;
  const fakeHash = await sha256Hex("jti-alarm-test");
  const imgResp = await doInstance.fetch(
    new Request("https://quota-do.internal/check-and-consume", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        endpoint: "image",
        limit: 5,
        nowSeconds: nowSec,
        appCheckJtiHash: fakeHash,
        appCheckExpiresAt: nowSec + 1800
      })
    })
  );
  assert.equal(imgResp.status, 200);
  await Promise.all(waited);
  assert.equal(alarmMs, nowSec * 1000 + DEFAULT_CLEANUP_ALARM_DELAY_MS);
});

test("11. Default daily limits (search 20, image_search 5, image 5) and separated env quota fallbacks", () => {
  assert.deepEqual(DEFAULT_DAILY_QUOTA_LIMITS, {
    search: 20,
    image_search: 5,
    image: 5
  });
  assert.deepEqual(resolveDailyQuotaLimits({}), {
    search: 20,
    image_search: 5,
    image: 5
  });
  assert.deepEqual(
    resolveDailyQuotaLimits({
      DAILY_QUOTA_SEARCH: "0",
      DAILY_QUOTA_IMAGE_SEARCH: "-5",
      DAILY_QUOTA_IMAGE: "-1"
    }),
    { search: 20, image_search: 5, image: 5 }
  );
  assert.deepEqual(
    resolveDailyQuotaLimits({
      DAILY_QUOTA_SEARCH: "abc",
      DAILY_QUOTA_IMAGE_SEARCH: "99999",
      DAILY_QUOTA_IMAGE: "99999"
    }),
    { search: 20, image_search: 5, image: 5 }
  );
  // DAILY_QUOTA_IMAGE_SEARCH falls back to valid DAILY_QUOTA_IMAGE when omitted
  assert.deepEqual(
    resolveDailyQuotaLimits(
      { DAILY_QUOTA_SEARCH: "12", DAILY_QUOTA_IMAGE: "3" },
      { search: Number.NaN, image: 0 }
    ),
    { search: 12, image_search: 3, image: 3 }
  );
  // Independent DAILY_QUOTA_IMAGE_SEARCH separates image-search quota from image-generation quota
  assert.deepEqual(
    resolveDailyQuotaLimits(
      {
        DAILY_QUOTA_SEARCH: "12",
        DAILY_QUOTA_IMAGE_SEARCH: "9",
        DAILY_QUOTA_IMAGE: "3"
      },
      { image_search: 15 }
    ),
    { search: 12, image_search: 15, image: 3 }
  );
});

test("12. Protected image endpoints reject missing jti while sharded ReplayGuardDO blocks cross-UID jti reuse", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const tokenA = await fixtures.signUser("uid_cross_a");
  const tokenB = await fixtures.signUser("uid_cross_b");
  const standardAcNoJti = await fixtures.signAppCheck();
  const limitedAcWithJti = await fixtures.signAppCheck("shared-jti-cross-uid");
  const harness = createSqliteQuotaNamespace();
  const replayHarness = createSqliteReplayGuardNamespace();

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: harness.namespace,
    REPLAY_GUARD_DO: replayHarness.namespace,
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)",
    AI: {
      async run() {
        return {
          image: Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46]).toString("base64")
        };
      }
    }
  };
  const wikiOkFetch = (async () =>
    new Response(JSON.stringify({ query: { pages: [] } }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    })) as typeof fetch;

  // Standard App Check token without jti is REJECTED on /v1/proxy/image-search and /v1/proxy/image
  const missingJtiImgSearch = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tokenA}`,
        [APP_CHECK_HEADER_NAME]: standardAcNoJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.90"
      },
      body: JSON.stringify({ query: "no-jti" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  assert.equal(missingJtiImgSearch.status, 403);
  assert.deepEqual(await missingJtiImgSearch.json(), { error: "app_check_limited_use_required" });

  const missingJtiImgGen = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tokenA}`,
        [APP_CHECK_HEADER_NAME]: standardAcNoJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.90"
      },
      body: JSON.stringify({ prompt: "no-jti" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(missingJtiImgGen.status, 403);
  assert.deepEqual(await missingJtiImgGen.json(), { error: "app_check_limited_use_required" });
  assert.equal(harness.getDb("uid_cross_a"), undefined);

  // Limited-use jti works once on uidA (200), is blocked on reuse by uidA (403),
  // AND is blocked cross-UID on uidB (403) without debiting uidB's quota.
  const aFirst = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tokenA}`,
        [APP_CHECK_HEADER_NAME]: limitedAcWithJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.90"
      },
      body: JSON.stringify({ query: "a1" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  assert.equal(aFirst.status, 200);

  const aSecond = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tokenA}`,
        [APP_CHECK_HEADER_NAME]: limitedAcWithJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.90"
      },
      body: JSON.stringify({ query: "a2" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  assert.equal(aSecond.status, 403);
  assert.deepEqual(await aSecond.json(), { error: "app_check_replay_detected" });

  const bFirst = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${tokenB}`,
        [APP_CHECK_HEADER_NAME]: limitedAcWithJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.91"
      },
      body: JSON.stringify({ query: "b1" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  assert.equal(bFirst.status, 403);
  assert.deepEqual(await bFirst.json(), { error: "app_check_replay_detected" });
  assert.equal(harness.getDb("uid_cross_b"), undefined);
});

test("13. Positive/negative Origin allowlist, invalid client IPs, duplicate security headers, unknown paths, and lying Content-Length", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_edge_cases");
  const appCheckToken = await fixtures.signAppCheck();
  const harness = createSqliteQuotaNamespace();

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: harness.namespace
  };

  // Positive Origin allowlist case passes guard and proceeds to Auth/AppCheck/DO
  const allowedOriginRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Origin: "https://app.alpha-ai.example",
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: appCheckToken,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.40"
      },
      body: JSON.stringify({ query: "allowed" })
    }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      guardConfig: { allowedOrigins: ["https://app.alpha-ai.example"] },
      nowSeconds: nowSec
    }
  );
  assert.equal(allowedOriginRes.status, 501);

  // Negative Origin allowlist case -> 403
  const disallowedOriginRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Origin: "https://evil.example",
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.40"
      },
      body: JSON.stringify({ q: "blocked" })
    }),
    {
      env,
      guardConfig: { allowedOrigins: ["https://app.alpha-ai.example"] }
    }
  );
  assert.equal(disallowedOriginRes.status, 403);

  // Invalid client IP inputs (overlong, non-IP chars, duplicate comma-joined header) -> 403
  for (const badIp of ["1".repeat(65), "198.51.100.1;drop", "198.51.100.1, 203.0.113.2"]) {
    const badIpRes = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "CF-Connecting-IP": badIp
        },
        body: JSON.stringify({ q: "x" })
      }),
      { env }
    );
    assert.equal(badIpRes.status, 403);
  }

  // Duplicate Authorization header -> 401
  const dupAuthHeaders = new Headers({
    "Content-Type": "application/json",
    "CF-Connecting-IP": "198.51.100.41"
  });
  dupAuthHeaders.append("Authorization", `Bearer ${authToken}`);
  dupAuthHeaders.append("Authorization", `Bearer ${authToken}`);
  const dupAuthRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: dupAuthHeaders,
      body: JSON.stringify({ q: "dup" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(dupAuthRes.status, 401);

  // Duplicate X-Firebase-AppCheck header -> 403
  const dupAcHeaders = new Headers({
    "Content-Type": "application/json",
    "CF-Connecting-IP": "198.51.100.41",
    Authorization: `Bearer ${authToken}`
  });
  dupAcHeaders.append(APP_CHECK_HEADER_NAME, appCheckToken);
  dupAcHeaders.append(APP_CHECK_HEADER_NAME, appCheckToken);
  const dupAcRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: dupAcHeaders,
      body: JSON.stringify({ q: "dup" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(dupAcRes.status, 403);

  // Unknown proxy path and trailing slash -> 404 after Auth/AppCheck/UID
  for (const path of ["/v1/proxy/unknown", "/v1/proxy/search/", "/v1/proxy/%73earch"]) {
    const unknownRes = await handleWorkerRequest(
      new Request(`https://worker.local${path}`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authToken}`,
          [APP_CHECK_HEADER_NAME]: appCheckToken,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.42"
        },
        body: JSON.stringify({ q: "x" })
      }),
      { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
    );
    assert.equal(unknownRes.status, 404);
  }

  // Lying small Content-Length with oversized streamed body -> 413
  const oversizedStream = new ReadableStream<Uint8Array>({
    start(controller) {
      const encoder = new TextEncoder();
      controller.enqueue(encoder.encode('{"q":"'));
      controller.enqueue(new Uint8Array(MAX_PROXY_BODY_BYTES + 10).fill(0x78));
      controller.enqueue(encoder.encode('"}'));
      controller.close();
    }
  });
  const lyingRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Content-Length": "10",
        "CF-Connecting-IP": "198.51.100.43"
      },
      body: oversizedStream,
      duplex: "half"
    } as RequestInit),
    { env }
  );
  assert.equal(lyingRes.status, 413);
});

test("14. UserQuotaDO rejects invalid payloads and checkAndConsumeDailyQuota rejects malformed DO responses", async () => {
  const harness = createSqliteQuotaNamespace();
  const stub = harness.namespace.get(harness.namespace.idFromName("uid_validation"));

  // Wrong method / path -> 404
  const getRes = await stub.fetch("https://quota-do.internal/check-and-consume", {
    method: "GET"
  });
  assert.equal(getRes.status, 404);

  const badPathRes = await stub.fetch("https://quota-do.internal/unknown", {
    method: "POST",
    body: "{}"
  });
  assert.equal(badPathRes.status, 404);

  // Malformed JSON -> 400
  const badJsonRes = await stub.fetch("https://quota-do.internal/check-and-consume", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: "{broken"
  });
  assert.equal(badJsonRes.status, 400);

  // Invalid payloads (NaN, Infinity, bad hash, partial hash/exp, invalid endpoint/limit) -> 400
  const badPayloads: unknown[] = [
    { endpoint: "video", limit: 5 },
    { endpoint: "search", limit: 0 },
    { endpoint: "search", limit: 10001 },
    { endpoint: "search", limit: 5, nowSeconds: -1 },
    { endpoint: "image", limit: 5, appCheckJtiHash: "not-a-sha256", appCheckExpiresAt: 1_766_000_000 },
    { endpoint: "image", limit: 5, appCheckJtiHash: "a".repeat(64) },
    { endpoint: "search", limit: 5, debitId: "bad id with spaces" }
  ];
  for (const payload of badPayloads) {
    const res = await stub.fetch("https://quota-do.internal/check-and-consume", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload)
    });
    assert.equal(res.status, 400);
  }

  // Direct NaN / Infinity checks (not representable in JSON)
  const db = harness.getDb("uid_validation");
  const doInstance = harness.getInstance("uid_validation");
  assert.ok(db && doInstance);
  assert.equal(
    doInstance.checkAndConsume({ endpoint: "search", limit: Number.NaN }).status,
    400
  );
  assert.equal(
    doInstance.checkAndConsume({
      endpoint: "search",
      limit: 5,
      nowSeconds: Number.POSITIVE_INFINITY
    }).status,
    400
  );

  // Malformed DO HTTP responses -> fail closed with 503
  const malformedResponses = [
    () => new Response("not json", { status: 200 }),
    () =>
      new Response(
        JSON.stringify({
          ok: true,
          utcDate: "2025-12-18",
          endpoint: "search",
          remaining: 4,
          limit: 5
        }),
        { status: 500 } // ok:true with HTTP 500 status mismatch
      ),
    () =>
      new Response(
        JSON.stringify({ ok: false, status: 429, error: "daily_quota_exceeded" }),
        { status: 200 } // ok:false with HTTP 200 status mismatch
      ),
    () =>
      new Response(
        JSON.stringify({
          ok: true,
          utcDate: "2025-12-18",
          endpoint: "image", // endpoint mismatch
          remaining: 4,
          limit: 5
        }),
        { status: 200 }
      )
  ];

  for (const makeResp of malformedResponses) {
    const ns: DurableObjectNamespaceLike = {
      idFromName: (name) => name,
      get: () => ({ fetch: async () => makeResp() })
    };
    const outcome = await checkAndConsumeDailyQuota(ns, "uid_test", {
      endpoint: "search",
      limit: 5
    });
    assert.deepEqual(outcome, {
      ok: false,
      status: 503,
      error: "quota_unavailable"
    });
  }
});

test("15. Phase E quota debit/refund ledger prevents double-debit and duplicate refunds", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const harness = createSqliteQuotaNamespace();
  const stub = harness.namespace.get(harness.namespace.idFromName("uid_ledger"));

  // First debit succeeds (remaining 19/20)
  const d1 = await stub.fetch("https://quota-do.internal/check-and-consume", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      endpoint: "search",
      limit: 20,
      nowSeconds: nowSec,
      debitId: "srv_debit_abc123"
    })
  });
  assert.equal(d1.status, 200);
  const d1Json = (await d1.json()) as { ok: true; remaining: number; utcDate: string };
  assert.equal(d1Json.remaining, 19);

  // Duplicate debit with same debitId is blocked with 409 (no double count)
  const dDup = await stub.fetch("https://quota-do.internal/check-and-consume", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      endpoint: "search",
      limit: 20,
      nowSeconds: nowSec,
      debitId: "srv_debit_abc123"
    })
  });
  assert.equal(dDup.status, 409);

  // Refund with wrong endpoint -> 403
  const rWrong = await stub.fetch("https://quota-do.internal/refund-debit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      debitId: "srv_debit_abc123",
      endpoint: "image",
      utcDate: d1Json.utcDate
    })
  });
  assert.equal(rWrong.status, 403);

  // Unknown debitId refund -> 404
  const rMissing = await stub.fetch("https://quota-do.internal/refund-debit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      debitId: "unknown_debit_id",
      endpoint: "search",
      utcDate: d1Json.utcDate
    })
  });
  assert.equal(rMissing.status, 404);

  // First valid refund decrements usage back to 0
  const r1 = await stub.fetch("https://quota-do.internal/refund-debit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      debitId: "srv_debit_abc123",
      endpoint: "search",
      utcDate: d1Json.utcDate
    })
  });
  assert.equal(r1.status, 200);
  assert.deepEqual(await r1.json(), { ok: true, alreadyRefunded: false, usedCount: 0 });

  // Second refund is an idempotent no-op (never double-refunds)
  const r2 = await stub.fetch("https://quota-do.internal/refund-debit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      debitId: "srv_debit_abc123",
      endpoint: "search",
      utcDate: d1Json.utcDate
    })
  });
  assert.equal(r2.status, 200);
  assert.deepEqual(await r2.json(), { ok: true, alreadyRefunded: true, usedCount: 0 });

  const db = harness.getDb("uid_ledger");
  assert.ok(db);
  const usageRow = db
    .prepare(`SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`)
    .get(d1Json.utcDate, "search") as { request_count: number };
  assert.equal(usageRow.request_count, 0);
});

test("16. Malformed SQLite request_count fails closed and rolls back refundDebit (L-1)", () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 15, 0, 0) / 1000);
  // Trigger initial schema + valid debit via DO directly using DatabaseSync.
  const db = new DatabaseSync(":memory:");
  const sql: SqlStorageLike = {
    exec(query: string, ...bindings: unknown[]) {
      const stmt = db.prepare(query);
      const isRead = /^\s*(SELECT|PRAGMA|WITH)/i.test(query);
      if (isRead) {
        return { toArray: () => stmt.all(...(bindings as never[])) as Array<Record<string, unknown>> };
      }
      stmt.run(...(bindings as never[]));
      return { toArray: () => [] };
    }
  };
  const storage = {
    sql,
    transactionSync<T>(closure: () => T): T {
      db.exec("BEGIN IMMEDIATE");
      try {
        const result = closure();
        db.exec("COMMIT");
        return result;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    }
  };
  const quotaDo = new UserQuotaDO({ storage });
  const debit = quotaDo.checkAndConsume({
    endpoint: "search",
    limit: 5,
    nowSeconds: nowSec,
    debitId: "dbt_l1_test_1"
  });
  assert.equal(debit.ok, true);
  if (!debit.ok) return;

  // Recreate daily_usage without strict INTEGER constraint to simulate corrupted text/negative value.
  db.exec(`ALTER TABLE daily_usage RENAME TO daily_usage_orig`);
  db.exec(`
    CREATE TABLE daily_usage (
      utc_date TEXT NOT NULL,
      endpoint TEXT NOT NULL,
      request_count,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (utc_date, endpoint)
    )
  `);
  db.prepare(
    `INSERT INTO daily_usage (utc_date, endpoint, request_count, updated_at) VALUES (?, ?, ?, ?)`
  ).run(debit.utcDate, "search", "corrupt", nowSec);

  // checkAndConsume must fail closed (never treat NaN >= limit as false!).
  assert.deepEqual(
    quotaDo.checkAndConsume({
      endpoint: "search",
      limit: 5,
      nowSeconds: nowSec,
      debitId: "dbt_l1_test_2"
    }),
    { ok: false, status: 503, error: "quota_unavailable" }
  );

  // refundDebit must fail closed AND roll back quota_debits.status so it stays 'debited'.
  assert.deepEqual(
    quotaDo.refundDebit({
      debitId: "dbt_l1_test_1",
      endpoint: "search",
      utcDate: debit.utcDate
    }),
    { ok: false, status: 503, error: "quota_unavailable" }
  );
  const debitRow = db
    .prepare(`SELECT status FROM quota_debits WHERE debit_id = ?`)
    .get("dbt_l1_test_1") as { status: string };
  assert.equal(debitRow.status, "debited");

  // If row is already refunded and count is corrupted, refundDebit fails closed with 503.
  db.prepare(`UPDATE quota_debits SET status = 'refunded' WHERE debit_id = ?`).run("dbt_l1_test_1");
  assert.deepEqual(
    quotaDo.refundDebit({
      debitId: "dbt_l1_test_1",
      endpoint: "search",
      utcDate: debit.utcDate
    }),
    { ok: false, status: 503, error: "quota_unavailable" }
  );

  // If daily_usage row is absent on an already-refunded debit, omit usedCount rather than guessing 0.
  db.exec(`DELETE FROM daily_usage`);
  assert.deepEqual(
    quotaDo.refundDebit({
      debitId: "dbt_l1_test_1",
      endpoint: "search",
      utcDate: debit.utcDate
    }),
    { ok: true, alreadyRefunded: true }
  );
});

test("17. refundDebit allows only debited/refunded states and fails closed on corrupted statuses (L-10)", () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 15, 30, 0) / 1000);
  const db = new DatabaseSync(":memory:");
  const sql: SqlStorageLike = {
    exec(query: string, ...bindings: unknown[]) {
      const stmt = db.prepare(query);
      const isRead = /^\s*(SELECT|PRAGMA|WITH)/i.test(query);
      if (isRead) {
        return { toArray: () => stmt.all(...(bindings as never[])) as Array<Record<string, unknown>> };
      }
      stmt.run(...(bindings as never[]));
      return { toArray: () => [] };
    }
  };
  const storage = {
    sql,
    transactionSync<T>(closure: () => T): T {
      db.exec("BEGIN IMMEDIATE");
      try {
        const result = closure();
        db.exec("COMMIT");
        return result;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    }
  };
  const quotaDo = new UserQuotaDO({ storage });

  // Seed two valid debits so daily_usage.request_count = 2.
  const d1 = quotaDo.checkAndConsume({
    endpoint: "search",
    limit: 5,
    nowSeconds: nowSec,
    debitId: "dbt_l10_valid"
  });
  const d2 = quotaDo.checkAndConsume({
    endpoint: "search",
    limit: 5,
    nowSeconds: nowSec,
    debitId: "dbt_l10_corrupt"
  });
  assert.equal(d1.ok && d2.ok, true);
  if (!d1.ok || !d2.ok) return;

  // Recreate quota_debits without NOT NULL on status to test NULL as well as unexpected strings.
  db.exec(`ALTER TABLE quota_debits RENAME TO quota_debits_orig`);
  db.exec(`
    CREATE TABLE quota_debits (
      debit_id TEXT PRIMARY KEY,
      utc_date TEXT NOT NULL,
      endpoint TEXT NOT NULL,
      status,
      expires_at INTEGER NOT NULL
    )
  `);
  db.exec(`INSERT INTO quota_debits SELECT * FROM quota_debits_orig`);
  db.exec(`DROP TABLE quota_debits_orig`);

  const readUsage = () =>
    (db
      .prepare(`SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`)
      .get(d1.utcDate, "search") as { request_count: number }).request_count;

  const badStatuses: Array<string | null> = ["unknown", "pending", "", null];
  for (const badStatus of badStatuses) {
    db.prepare(`UPDATE quota_debits SET status = ? WHERE debit_id = ?`).run(
      badStatus,
      "dbt_l10_corrupt"
    );
    assert.deepEqual(
      quotaDo.refundDebit({
        debitId: "dbt_l10_corrupt",
        endpoint: "search",
        utcDate: d1.utcDate
      }),
      { ok: false, status: 503, error: "quota_unavailable" }
    );
    // Usage must NEVER decrement on unexpected/corrupted status, and status stays unchanged.
    assert.equal(readUsage(), 2);
    const persisted = db
      .prepare(`SELECT status FROM quota_debits WHERE debit_id = ?`)
      .get("dbt_l10_corrupt") as { status: string | null };
    assert.equal(persisted.status, badStatus);
  }

  // Valid "debited" -> "refunded" transition decrements 2 -> 1.
  assert.deepEqual(
    quotaDo.refundDebit({
      debitId: "dbt_l10_valid",
      endpoint: "search",
      utcDate: d1.utcDate
    }),
    { ok: true, alreadyRefunded: false, usedCount: 1 }
  );
  assert.equal(readUsage(), 1);

  // Valid "refunded" remains idempotent (no double decrement).
  assert.deepEqual(
    quotaDo.refundDebit({
      debitId: "dbt_l10_valid",
      endpoint: "search",
      utcDate: d1.utcDate
    }),
    { ok: true, alreadyRefunded: true, usedCount: 1 }
  );
  assert.equal(readUsage(), 1);
});

test("18. validateProtectedProxyRequest bounds reader.cancel() on oversized and interrupted streams (L-14)", async () => {
  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // 1. Oversized stream with rejecting cancel() returns 413 safely.
    const rejectingOversize = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(MAX_PROXY_BODY_BYTES + 16).fill(0x61));
      },
      cancel() {
        return Promise.reject(new Error("req_cancel_reject"));
      }
    });
    const resReject = await validateProtectedProxyRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: rejectingOversize,
        duplex: "half"
      } as RequestInit)
    );
    assert.deepEqual(resReject, {
      ok: false,
      status: 413,
      error: "payload_too_large"
    });

    // 2. Oversized stream with non-resolving cancel() returns 413 within bounded timeout.
    const hangingOversize = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(MAX_PROXY_BODY_BYTES + 16).fill(0x62));
      },
      cancel() {
        return new Promise<void>(() => {});
      }
    });
    const t0 = Date.now();
    const resHang = await validateProtectedProxyRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: hangingOversize,
        duplex: "half"
      } as RequestInit)
    );
    assert.deepEqual(resHang, {
      ok: false,
      status: 413,
      error: "payload_too_large"
    });
    assert.equal(Date.now() - t0 < 1500, true);

    // 3. Interrupted/erroring stream with non-resolving cancel() fails safely with 400.
    const errorStream = new ReadableStream<Uint8Array>({
      pull(controller) {
        controller.error(new Error("client_reset"));
      },
      cancel() {
        return new Promise<void>(() => {});
      }
    });
    const resErr = await validateProtectedProxyRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: errorStream,
        duplex: "half"
      } as RequestInit)
    );
    assert.deepEqual(resErr, {
      ok: false,
      status: 400,
      error: "invalid_json"
    });

    await Promise.resolve();
    await Promise.resolve();
    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("19. validateProtectedProxyRequest enforces bounded wall-clock timeout on stalled and slow-drip request streams", async () => {
  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // A. Stalled stream aborts at wall-clock timeout, returns 408 request_timeout, and cancels stream
    let stalledCancelled = false;
    const stalledStream = new ReadableStream<Uint8Array>({
      start() {},
      cancel() {
        stalledCancelled = true;
        return new Promise<void>(() => {});
      }
    });
    const t0 = Date.now();
    const stalledRes = await validateProtectedProxyRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: stalledStream,
        duplex: "half"
      } as RequestInit),
      { bodyReadTimeoutMs: 40 }
    );
    assert.deepEqual(stalledRes, {
      ok: false,
      status: 408,
      error: "request_timeout"
    });
    assert.equal(stalledCancelled, true);
    assert.equal(Date.now() - t0 < 1000, true);

    // B. Slow-drip stream cannot defeat wall-clock timeout by emitting periodic bytes
    let dripCancelled = false;
    let dripTimer: ReturnType<typeof setTimeout> | undefined;
    const slowDripStream = new ReadableStream<Uint8Array>({
      start(controller) {
        const pushNext = () => {
          try {
            controller.enqueue(new TextEncoder().encode(" "));
            dripTimer = setTimeout(pushNext, 15);
          } catch {
            // Stream already closed/cancelled
          }
        };
        controller.enqueue(new TextEncoder().encode('{"query":"hi"'));
        dripTimer = setTimeout(pushNext, 15);
      },
      cancel() {
        dripCancelled = true;
        if (dripTimer !== undefined) {
          clearTimeout(dripTimer);
        }
        return Promise.reject(new Error("late_cancel_rejection"));
      }
    });
    const t1 = Date.now();
    const dripRes = await validateProtectedProxyRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: slowDripStream,
        duplex: "half"
      } as RequestInit),
      { bodyReadTimeoutMs: 45 }
    );
    assert.deepEqual(dripRes, {
      ok: false,
      status: 408,
      error: "request_timeout"
    });
    assert.equal(dripCancelled, true);
    assert.equal(Date.now() - t1 < 1000, true);

    // C. handleWorkerRequest surfaces HTTP 408 request_timeout before IP limiter or Auth
    let ipLimiterCalled = false;
    const workerStream = new ReadableStream<Uint8Array>({
      start() {},
      cancel() {}
    });
    const workerRes = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.44"
        },
        body: workerStream,
        duplex: "half"
      } as RequestInit),
      {
        guardConfig: { bodyReadTimeoutMs: 30 },
        env: {
          IP_BURST_LIMITER: {
            limit: async () => {
              ipLimiterCalled = true;
              return { success: true };
            }
          }
        }
      }
    );
    assert.equal(workerRes.status, 408);
    assert.deepEqual(await workerRes.json(), { error: "request_timeout" });
    assert.equal(ipLimiterCalled, false);

    await new Promise((r) => setTimeout(r, 30));
    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("20. validateProtectedProxyRequest clears body timer on fast reads and clamps invalid bodyReadTimeoutMs", async () => {
  const realSetTimeout = globalThis.setTimeout;
  const realClearTimeout = globalThis.clearTimeout;
  const cases: Array<{ readonly input: number | undefined; readonly expected: number }> = [
    { input: undefined, expected: 5000 },
    { input: Number.NaN, expected: 5000 },
    { input: Number.POSITIVE_INFINITY, expected: 5000 },
    { input: 0, expected: 5000 },
    { input: -100, expected: 5000 },
    { input: 1, expected: 10 },
    { input: 999_999, expected: 15_000 }
  ];

  for (const tc of cases) {
    const delays: number[] = [];
    let cleared = 0;
    globalThis.setTimeout = ((fn: (...args: unknown[]) => void, delay?: number, ...args: unknown[]) => {
      delays.push(typeof delay === "number" ? delay : 0);
      return realSetTimeout(fn, delay, ...args);
    }) as typeof setTimeout;
    globalThis.clearTimeout = ((id?: ReturnType<typeof setTimeout>) => {
      cleared++;
      realClearTimeout(id);
    }) as typeof clearTimeout;
    try {
      const res = await validateProtectedProxyRequest(
        new Request("https://worker.local/v1/proxy/search", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ query: "hello" })
        }),
        { bodyReadTimeoutMs: tc.input }
      );
      assert.equal(res.ok, true);
      assert.equal(delays[0], tc.expected, `input=${String(tc.input)}`);
      assert.equal(cleared >= 1, true);
    } finally {
      globalThis.setTimeout = realSetTimeout;
      globalThis.clearTimeout = realClearTimeout;
    }
  }
});

test("21. ReplayGuardDO enforces unified global token_id_hash across endpoints, migrates legacy PKs, and keeps quotas separated", async () => {
  assert.equal(ExportedReplayGuardDO, ReplayGuardDO);
  assert.equal(REPLAY_GUARD_SHARD_COUNT, 16);

  const seenShards = new Set<string>();
  const hexDigits = "0123456789abcdef";
  for (let i = 0; i < hexDigits.length; i++) {
    const ch = hexDigits[i];
    const hash = `${ch}${"a".repeat(63)}`;
    assert.equal(getReplayShardIndex(hash), i);
    const shardName = getReplayShardName(hash);
    assert.equal(shardName, `replay-shard:${ch}`);
    seenShards.add(shardName);
  }
  assert.equal(seenShards.size, 16);
  assert.throws(() => getReplayShardName("not-a-sha256-hash"), /invalid_jti_hash/);

  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const replayHarness = createSqliteReplayGuardNamespace();
  const sharedHash = await sha256Hex("unified-replay-jti-1");
  const reverseHash = await sha256Hex("unified-replay-jti-2");

  // Unified global token_id_hash blocks cross-endpoint replay in BOTH directions
  // (image_search -> image AND image -> image_search) inside the deterministic shard.
  const imgSearchFirst = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image_search",
    jtiHash: sharedHash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.deepEqual(imgSearchFirst, { ok: true });

  const imgSearchDup = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image_search",
    jtiHash: sharedHash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.deepEqual(imgSearchDup, {
    ok: false,
    status: 403,
    error: "app_check_replay_detected"
  });

  const crossEndpointImgGen = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image",
    jtiHash: sharedHash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.deepEqual(crossEndpointImgGen, {
    ok: false,
    status: 403,
    error: "app_check_replay_detected"
  });

  const imgGenFirst = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image",
    jtiHash: reverseHash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.deepEqual(imgGenFirst, { ok: true });

  const crossEndpointImgSearch = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image_search",
    jtiHash: reverseHash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.deepEqual(crossEndpointImgSearch, {
    ok: false,
    status: 403,
    error: "app_check_replay_detected"
  });

  // Verify safe in-place migration of legacy composite (scope, token_id_hash) SQLite table
  const legacyDb = new DatabaseSync(":memory:");
  legacyDb.exec(`
    CREATE TABLE replay_tokens (
      scope TEXT NOT NULL,
      token_id_hash TEXT NOT NULL,
      expires_at INTEGER NOT NULL,
      PRIMARY KEY (scope, token_id_hash)
    );
    CREATE INDEX idx_replay_guard_expires ON replay_tokens(expires_at);
  `);
  const legacyHash = await sha256Hex("legacy-composite-row");
  legacyDb.prepare(`INSERT INTO replay_tokens (scope, token_id_hash, expires_at) VALUES (?, ?, ?)`).run(
    "image_search",
    legacyHash,
    nowSec + 120
  );
  legacyDb.prepare(`INSERT INTO replay_tokens (scope, token_id_hash, expires_at) VALUES (?, ?, ?)`).run(
    "image",
    legacyHash,
    nowSec + 450
  );
  const legacyDo = new ReplayGuardDO({
    storage: {
      sql: {
        exec(query: string, ...bindings: unknown[]) {
          const trimmed = query.trim();
          const stmt = legacyDb.prepare(trimmed);
          const params = bindings.map((v) =>
            v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
          );
          if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
            return { toArray: () => stmt.all(...params) as Array<Record<string, unknown>> };
          }
          stmt.run(...params);
          return { toArray: () => [] };
        }
      },
      transactionSync<T>(closure: () => T): T {
        legacyDb.exec("BEGIN IMMEDIATE");
        try {
          const r = closure();
          legacyDb.exec("COMMIT");
          return r;
        } catch (err) {
          legacyDb.exec("ROLLBACK");
          throw err;
        }
      }
    }
  });
  const migratedBlocked = legacyDo.checkAndConsume({
    scope: "image",
    jtiHash: legacyHash,
    expiresAt: nowSec + 500,
    nowSeconds: nowSec
  });
  assert.deepEqual(migratedBlocked, {
    ok: false,
    status: 403,
    error: "app_check_replay_detected"
  });
  const migratedRow = legacyDb
    .prepare(`SELECT token_id_hash, expires_at FROM replay_tokens WHERE token_id_hash = ?`)
    .get(legacyHash) as { token_id_hash: string; expires_at: number };
  assert.equal(migratedRow.expires_at, nowSec + 450);

  // Worker rejects cross-endpoint jti replay over HTTP before quota debit AND preserves separate quotas
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_sep_quota");
  const quotaHarness = createSqliteQuotaNamespace();
  const sampleJpegB64 = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46]).toString("base64");
  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: quotaHarness.namespace,
    REPLAY_GUARD_DO: replayHarness.namespace,
    DAILY_QUOTA_IMAGE_SEARCH: "2",
    DAILY_QUOTA_IMAGE: "1",
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)",
    AI: {
      async run() {
        return { image: sampleJpegB64 };
      }
    }
  };
  const wikiOkFetch = (async () =>
    new Response(JSON.stringify({ query: { pages: [] } }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    })) as typeof fetch;

  const jti1 = await fixtures.signAppCheck("sep-img-jti-1");
  const jti2 = await fixtures.signAppCheck("sep-img-jti-2");
  const jti3 = await fixtures.signAppCheck("sep-img-jti-3");
  const jtiGen1 = await fixtures.signAppCheck("sep-gen-jti-1");

  const s1 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: jti1,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.120"
      },
      body: JSON.stringify({ query: "q1" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );

  // Disabled /v1/proxy/image with fresh jti returns 501 disabled BEFORE ReplayGuardDO and BEFORE UserQuotaDO.
  const disabledImgGenRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: jtiGen1,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.120"
      },
      body: JSON.stringify({ prompt: "sunset" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(disabledImgGenRes.status, 501);
  assert.equal(((await disabledImgGenRes.json()) as { status: string }).status, "disabled");

  // Because 501 disabled short-circuited before ReplayGuardDO, jtiGen1 can still be redeemed once on /v1/proxy/image-search!
  const s2 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: jtiGen1,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.120"
      },
      body: JSON.stringify({ query: "q2" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  const s3 = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/image-search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: jti3,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.120"
      },
      body: JSON.stringify({ query: "q3" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: wikiOkFetch }
  );
  assert.equal(s1.status, 200);
  assert.equal(s1.headers.get("X-Alpha-Remaining-Quota"), "1");
  assert.equal(s2.status, 200);
  assert.equal(s2.headers.get("X-Alpha-Remaining-Quota"), "0");
  assert.equal(s3.status, 429);

  // Direct ReplayGuardDO + UserQuotaDO bucket isolation verification across endpoints:
  // Exhausted image_search quota does NOT block separate `image` bucket, and consumed `jti2` is rejected across scopes.
  const jti2Hash = await sha256Hex("sep-img-jti-2");
  const rgConsume = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image_search",
    jtiHash: jti2Hash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.equal(rgConsume.ok, true);
  const rgCrossScope = await checkAndConsumeGlobalReplay(replayHarness.namespace, {
    scope: "image",
    jtiHash: jti2Hash,
    expiresAt: nowSec + 300,
    nowSeconds: nowSec
  });
  assert.equal(rgCrossScope.ok, false);
  if (!rgCrossScope.ok) {
    assert.equal(rgCrossScope.error, "app_check_replay_detected");
  }

  const quotaOk = await checkAndConsumeDailyQuota(quotaHarness.namespace, "uid_sep_quotas", {
    endpoint: "image",
    limit: 1,
    nowSeconds: nowSec,
    debitId: "sep-img-debit-1"
  });
  assert.equal(quotaOk.ok, true);
  const quotaExceeded = await checkAndConsumeDailyQuota(quotaHarness.namespace, "uid_sep_quotas", {
    endpoint: "image",
    limit: 1,
    nowSeconds: nowSec,
    debitId: "sep-img-debit-2"
  });
  assert.equal(quotaExceeded.ok, false);
  if (!quotaExceeded.ok) {
    assert.equal(quotaExceeded.status, 429);
  }
});

test("22. Concurrent duplicate App Check jti requests across different UIDs atomically permit strictly one", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const uids = [
    "uid_conc_1",
    "uid_conc_2",
    "uid_conc_3",
    "uid_conc_4",
    "uid_conc_5"
  ];
  const userTokens = await Promise.all(uids.map((uid) => fixtures.signUser(uid)));
  const sharedJtiAc = await fixtures.signAppCheck("concurrent-cross-uid-jti-1");
  const quotaHarness = createSqliteQuotaNamespace();
  const replayHarness = createSqliteReplayGuardNamespace();

  let upstreamCalls = 0;
  const wikiOkFetch = (async () => {
    upstreamCalls += 1;
    return new Response(JSON.stringify({ query: { pages: [] } }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: quotaHarness.namespace,
    REPLAY_GUARD_DO: replayHarness.namespace,
    DAILY_QUOTA_IMAGE_SEARCH: "5",
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
  };

  // Fire 10 concurrent requests across 5 distinct UIDs (2 per UID) with the same jti
  const responses = await Promise.all(
    Array.from({ length: 10 }, (_, idx) =>
      handleWorkerRequest(
        new Request("https://worker.local/v1/proxy/image-search", {
          method: "POST",
          headers: {
            Authorization: `Bearer ${userTokens[idx % userTokens.length]}`,
            [APP_CHECK_HEADER_NAME]: sharedJtiAc,
            "Content-Type": "application/json",
            "CF-Connecting-IP": `198.51.100.${10 + idx}`
          },
          body: JSON.stringify({ query: `concurrent-${idx}` })
        }),
        {
          env,
          auth: fixtures.authOpts,
          appCheck: fixtures.appCheckOpts,
          nowSeconds: nowSec,
          providerFetchFn: wikiOkFetch
        }
      )
    )
  );

  const okResponses = responses.filter((r) => r.status === 200);
  const replayBlocked = responses.filter((r) => r.status === 403);
  assert.equal(okResponses.length, 1);
  assert.equal(replayBlocked.length, 9);
  assert.equal(upstreamCalls, 1);

  for (const blocked of replayBlocked) {
    assert.deepEqual(await blocked.json(), { error: "app_check_replay_detected" });
  }

  // Strictly one UID received a quota debit; all other UIDs had zero DB state created
  let debitedUidCount = 0;
  for (const uid of uids) {
    const db = quotaHarness.getDb(uid);
    if (db) {
      debitedUidCount += 1;
      const row = db
        .prepare(`SELECT request_count FROM daily_usage WHERE endpoint = ?`)
        .get("image_search") as { request_count: number };
      assert.equal(row.request_count, 1);
    }
  }
  assert.equal(debitedUidCount, 1);
});

test("23. ReplayGuardDO alarm() cleans expired tokens in bounded 200-row batches, retries on schema rollback, and stops when empty", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const db = new DatabaseSync(":memory:");
  let shouldFailOnce = true;
  let throwOnSetAlarm = false;
  let alarmMs: number | null = null;
  const scheduledAlarms: number[] = [];

  const sql: SqlStorageLike = {
    exec(query: string, ...bindings: unknown[]) {
      const trimmed = query.trim();
      const stmt = db.prepare(trimmed);
      const normalized = bindings.map((v) =>
        v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
      );
      if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
        return { toArray: () => stmt.all(...normalized) as Array<Record<string, unknown>> };
      }
      stmt.run(...normalized);
      return { toArray: () => [] };
    }
  };

  const storage: DurableObjectStorageLike = {
    sql,
    transactionSync<T>(closure: () => T): T {
      db.exec("BEGIN IMMEDIATE");
      try {
        const result = closure();
        if (shouldFailOnce) {
          shouldFailOnce = false;
          throw new Error("Simulated mid-tx failure");
        }
        db.exec("COMMIT");
        return result;
      } catch (err) {
        db.exec("ROLLBACK");
        throw err;
      }
    },
    async getAlarm() {
      return alarmMs;
    },
    async setAlarm(time: number | Date) {
      if (throwOnSetAlarm) {
        throw new Error("Alarm write failed");
      }
      const ms = time instanceof Date ? time.getTime() : time;
      alarmMs = ms;
      scheduledAlarms.push(ms);
    }
  };

  const doInstance = new ReplayGuardDO({ storage });
  const testHash = await sha256Hex("alarm-cleanup-test-jti");

  // First transaction fails mid-init -> rolls back DDL and returns 503
  assert.deepEqual(
    doInstance.checkAndConsume({
      scope: "image_search",
      jtiHash: testHash,
      expiresAt: nowSec + 500,
      nowSeconds: nowSec
    }),
    { ok: false, status: 503, error: "replay_guard_unavailable" }
  );
  assert.equal(
    db.prepare(`SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'replay_tokens'`).all().length,
    0
  );

  // Retry succeeds cleanly and alarm scheduling failure does not fail fetch response
  throwOnSetAlarm = true;
  const okResp = await doInstance.fetch(
    new Request("https://replay-guard-do.internal/check-and-consume-replay", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        scope: "image_search",
        jtiHash: testHash,
        expiresAt: nowSec + 500,
        nowSeconds: nowSec
      })
    })
  );
  assert.equal(okResp.status, 200);
  throwOnSetAlarm = false;

  // Insert 250 expired rows + 1 future row at nowSec + 900
  const insertStmt = db.prepare(
    `INSERT INTO replay_tokens (scope, token_id_hash, expires_at) VALUES (?, ?, ?)`
  );
  for (let i = 0; i < 250; i++) {
    insertStmt.run("image_search", `${i.toString(16).padStart(64, "0")}`, nowSec - 10);
  }
  insertStmt.run("image", `${"f".repeat(64)}`, nowSec + 900);

  // First cleanup deletes bounded batch of 200 and schedules 60s continuation
  const alarmsBeforeBatch1 = scheduledAlarms.length;
  const batch1 = await doInstance.runScheduledCleanup(nowSec);
  assert.equal(batch1.deletedReplay, 200);
  assert.equal(batch1.hasMoreExpired, true);
  assert.equal(batch1.nextReplayExpirySeconds, nowSec + 500);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch1 + 1);
  assert.equal(alarmMs, nowSec * 1000 + DEFAULT_REPLAY_CLEANUP_CONTINUATION_DELAY_MS);

  // Second cleanup deletes remaining 50 and schedules single wakeup at earliest active expiry (nowSec + 501)
  const alarmsBeforeBatch2 = scheduledAlarms.length;
  const batch2 = await doInstance.runScheduledCleanup(nowSec);
  assert.equal(batch2.deletedReplay, 50);
  assert.equal(batch2.hasMoreExpired, false);
  assert.equal(batch2.nextReplayExpirySeconds, nowSec + 500);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch2 + 1);
  assert.equal(alarmMs, (nowSec + 501) * 1000);

  // After all tokens expire, cleanup deletes remaining 2 rows and schedules NO further alarms
  const alarmsBeforeBatch3 = scheduledAlarms.length;
  const batch3 = await doInstance.runScheduledCleanup(nowSec + 1000);
  assert.equal(batch3.deletedReplay, 2);
  assert.equal(batch3.hasMoreExpired, false);
  assert.equal(batch3.nextReplayExpirySeconds, null);
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch3);

  // Cloudflare runtime alarm(alarmInfo) entrypoint executes cleanly on empty shard without rescheduling
  await doInstance.alarm({ retryCount: 0, isRetry: false });
  assert.equal(scheduledAlarms.length, alarmsBeforeBatch3);

  // Verify initial alarm delay clamps cleanly within [60s, 1h] when unset
  alarmMs = null;
  const longLivedHash = await sha256Hex("long-lived-jti");
  const longResp = await doInstance.fetch(
    new Request("https://replay-guard-do.internal/check-and-consume-replay", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        scope: "image_search",
        jtiHash: longLivedHash,
        expiresAt: nowSec + 7200,
        nowSeconds: nowSec
      })
    })
  );
  assert.equal(longResp.status, 200);
  assert.equal(alarmMs, nowSec * 1000 + DEFAULT_REPLAY_CLEANUP_ALARM_DELAY_MS);
});

test("24. Protected image endpoints reject standard App Check tokens (missing jti) while /v1/proxy/search still permits them", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_missing_jti_compat");
  const standardAcNoJti = await fixtures.signAppCheck();
  const quotaHarness = createSqliteQuotaNamespace();

  const env: Env = {
    IP_BURST_LIMITER: createWindowRateLimiter(100),
    UID_BURST_LIMITER: createWindowRateLimiter(100),
    USER_QUOTA_DO: quotaHarness.namespace,
    EXA_API_KEY: "exa_compat_key",
    WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)",
    AI: {
      async run() {
        return {
          image: Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46]).toString("base64")
        };
      }
    }
  };
  const okFetch = (async (input: RequestInfo | URL) => {
    const u = String(input);
    if (u.startsWith("https://commons.wikimedia.org/")) {
      return new Response(JSON.stringify({ query: { pages: [] } }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    }
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  for (let i = 0; i < 2; i++) {
    const imgRes = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/image-search", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authToken}`,
          [APP_CHECK_HEADER_NAME]: standardAcNoJti,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.130"
        },
        body: JSON.stringify({ query: `compat-img-${i}` })
      }),
      { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: okFetch }
    );
    assert.equal(imgRes.status, 403);
    assert.deepEqual(await imgRes.json(), { error: "app_check_limited_use_required" });

    const genRes = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/image", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authToken}`,
          [APP_CHECK_HEADER_NAME]: standardAcNoJti,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.130"
        },
        body: JSON.stringify({ prompt: `compat-gen-${i}` })
      }),
      { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
    );
    assert.equal(genRes.status, 403);
    assert.deepEqual(await genRes.json(), { error: "app_check_limited_use_required" });
  }

  const searchRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authToken}`,
        [APP_CHECK_HEADER_NAME]: standardAcNoJti,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.130"
      },
      body: JSON.stringify({ query: "compat-search" })
    }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: okFetch }
  );
  assert.equal(searchRes.status, 200);
});

test("25. ReplayGuardDO and UserQuotaDO errors fail closed (503) for protected high-cost operations without debiting quota", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createAuthFixtures(nowSec);
  const authToken = await fixtures.signUser("uid_fail_closed");
  const limitedJtiAc = await fixtures.signAppCheck("fail-closed-jti-1");
  const standardNoJtiAc = await fixtures.signAppCheck();

  let upstreamCalls = 0;
  const neverCalledFetch = (async () => {
    upstreamCalls += 1;
    throw new Error("Upstream must never be called when DO fails closed");
  }) as typeof fetch;

  async function callImageSearch(env: Env, acJwt: string) {
    return handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/image-search", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authToken}`,
          [APP_CHECK_HEADER_NAME]: acJwt,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.140"
        },
        body: JSON.stringify({ query: "aurora" })
      }),
      {
        env,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: neverCalledFetch
      }
    );
  }

  // A. Missing REPLAY_GUARD_DO when jti is present on protected image-search -> 503 fail-closed, 0 quota debit
  const quotaA = createSqliteQuotaNamespace();
  const missingReplayRes = await callImageSearch(
    {
      IP_BURST_LIMITER: createWindowRateLimiter(100),
      UID_BURST_LIMITER: createWindowRateLimiter(100),
      USER_QUOTA_DO: quotaA.namespace,
      WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
    },
    limitedJtiAc
  );
  assert.equal(missingReplayRes.status, 503);
  assert.deepEqual(await missingReplayRes.json(), { error: "replay_guard_unavailable" });
  assert.equal(quotaA.getDb("uid_fail_closed"), undefined);

  // B. Throwing REPLAY_GUARD_DO -> 503 fail-closed, 0 quota debit
  const quotaB = createSqliteQuotaNamespace();
  const throwingReplayRes = await callImageSearch(
    {
      IP_BURST_LIMITER: createWindowRateLimiter(100),
      UID_BURST_LIMITER: createWindowRateLimiter(100),
      USER_QUOTA_DO: quotaB.namespace,
      REPLAY_GUARD_DO: {
        idFromName: (name) => name,
        get: () => ({
          fetch: async () => {
            throw new Error("Replay DO unavailable");
          }
        })
      },
      WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
    },
    limitedJtiAc
  );
  assert.equal(throwingReplayRes.status, 503);
  assert.deepEqual(await throwingReplayRes.json(), { error: "replay_guard_unavailable" });
  assert.equal(quotaB.getDb("uid_fail_closed"), undefined);

  // C. Malformed ReplayGuardDO HTTP/JSON responses -> 503 fail-closed, 0 quota debit
  const malformedBodies: Array<() => Response> = [
    () => new Response("not-json", { status: 200 }),
    () => new Response(JSON.stringify({ ok: true }), { status: 500 }),
    () =>
      new Response(
        JSON.stringify({ ok: false, status: 403, error: "app_check_replay_detected" }),
        { status: 200 }
      ),
    () =>
      new Response(
        JSON.stringify({ ok: false, status: 418, error: "unexpected_status" }),
        { status: 418 }
      )
  ];
  for (const makeResp of malformedBodies) {
    const quotaC = createSqliteQuotaNamespace();
    const res = await callImageSearch(
      {
        IP_BURST_LIMITER: createWindowRateLimiter(100),
        UID_BURST_LIMITER: createWindowRateLimiter(100),
        USER_QUOTA_DO: quotaC.namespace,
        REPLAY_GUARD_DO: {
          idFromName: (name) => name,
          get: () => ({ fetch: async () => makeResp() })
        },
        WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
      },
      limitedJtiAc
    );
    assert.equal(res.status, 503);
    assert.deepEqual(await res.json(), { error: "replay_guard_unavailable" });
    assert.equal(quotaC.getDb("uid_fail_closed"), undefined);
  }

  // D. Throwing USER_QUOTA_DO on protected image-search -> 503 fail-closed
  const replayHarnessD = createSqliteReplayGuardNamespace();
  const limitedJtiD = await fixtures.signAppCheck("fail-closed-quota-jti-d");
  const throwingQuotaRes = await callImageSearch(
    {
      IP_BURST_LIMITER: createWindowRateLimiter(100),
      UID_BURST_LIMITER: createWindowRateLimiter(100),
      REPLAY_GUARD_DO: replayHarnessD.namespace,
      USER_QUOTA_DO: {
        idFromName: (name) => name,
        get: () => ({
          fetch: async () => {
            throw new Error("Quota DO unavailable");
          }
        })
      },
      WIKIMEDIA_USER_AGENT: "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)"
    },
    limitedJtiD
  );
  assert.equal(throwingQuotaRes.status, 503);
  assert.deepEqual(await throwingQuotaRes.json(), { error: "quota_unavailable" });
  assert.equal(upstreamCalls, 0);
});


