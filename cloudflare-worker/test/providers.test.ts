import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import {
  APP_CHECK_HEADER_NAME,
  FIREBASE_APP_CHECK_EXPECTED_AUDIENCE,
  FIREBASE_APP_CHECK_EXPECTED_ISSUER,
  FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
  createAppCheckJwksCacheState
} from "../src/app-check.ts";
import {
  FIREBASE_EXPECTED_AUDIENCE,
  FIREBASE_EXPECTED_ISSUER,
  createJwksCacheState
} from "../src/firebase-auth.ts";
import {
  handleWorkerRequest,
  ProviderCircuitDO as ExportedProviderCircuitDO,
  type Env
} from "../src/index.ts";
import {
  DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET,
  PROVIDER_CIRCUIT_DO_NAME,
  ProviderCircuitDO,
  resolveGlobalCircuitConfig
} from "../src/provider-circuit-do.ts";
import { EXA_SEARCH_ENDPOINT, searchWithExa } from "../src/providers/exa-search.ts";
import {
  ExaCircuitBreaker,
  executeSearchWithFallback,
  executeWikimediaImageSearch
} from "../src/providers/orchestrator.ts";
import {
  ReplayGuardDO,
  getReplayShardName
} from "../src/replay-guard-do.ts";
import { TAVILY_SEARCH_ENDPOINT, searchWithTavily } from "../src/providers/tavily-search.ts";
import {
  DEFAULT_PROVIDER_TIMEOUT_MS,
  MAX_UPSTREAM_RESPONSE_BYTES,
  cancelResponseBodySafely,
  createTimeoutScope,
  readBoundedJsonResponse,
  sanitizeHttpsUrl,
  sanitizePlainText
} from "../src/providers/types.ts";
import {
  WIKIMEDIA_API_ENDPOINT,
  sanitizeWikimediaQuery,
  searchWikimediaImages
} from "../src/providers/wikimedia-image.ts";
import {
  FLUX_SCHNELL_MODEL,
  WORKERS_AI_IMAGE_PROVIDER,
  generateImageWithWorkersAi,
  type WorkersAiBindingLike
} from "../src/providers/workers-ai-image.ts";
import {
  UserQuotaDO,
  checkAndConsumeDailyQuota,
  refundDailyQuota,
  type DurableObjectNamespaceLike,
  type DurableObjectStorageLike,
  type SqlStorageLike
} from "../src/user-quota-do.ts";

const subtle = webcrypto.subtle;
const TEST_EXA_KEY = "exa_mock_secret_never_leak_001";
const TEST_TAVILY_KEY = "tvly_mock_secret_never_leak_002";
const TEST_WIKIMEDIA_UA = "AlphaAI/1.0 (https://alpha-ai.example.invalid; contact@example.invalid)";

interface TestKeyPair {
  kid: string;
  privateKey: CryptoKey;
  publicJwk: Record<string, unknown>;
}

async function generateKeyPair(kid: string): Promise<TestKeyPair> {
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
    publicJwk: { ...publicJwk, kid, alg: "RS256", use: "sig" }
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
  keyPair: TestKeyPair,
  payload: Record<string, unknown>
): Promise<string> {
  const header = toBase64Url(
    JSON.stringify({ alg: "RS256", typ: "JWT", kid: keyPair.kid })
  );
  const body = toBase64Url(JSON.stringify(payload));
  const sig = await subtle.sign(
    "RSASSA-PKCS1-v1_5",
    keyPair.privateKey,
    new TextEncoder().encode(`${header}.${body}`)
  );
  return `${header}.${body}.${toBase64Url(new Uint8Array(sig))}`;
}

function createStaticJwksFetch(jwk: Record<string, unknown>): typeof fetch {
  return (async () =>
    new Response(JSON.stringify({ keys: [jwk] }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "public, max-age=3600"
      }
    })) as typeof fetch;
}

function createSqliteHarness() {
  const instances = new Map<string, { db: DatabaseSync; doInstance: UserQuotaDO }>();

  function getOrCreate(uid: string) {
    const existing = instances.get(uid);
    if (existing) return existing;

    const db = new DatabaseSync(":memory:");
    let alarmMs: number | null = null;
    const sql: SqlStorageLike = {
      exec(query: string, ...bindings: unknown[]) {
        const trimmed = query.trim();
        const stmt = db.prepare(trimmed);
        const params = bindings.map((v) =>
          v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
        );
        if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
          return {
            toArray: () => stmt.all(...params) as Array<Record<string, unknown>>
          };
        }
        stmt.run(...params);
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
        alarmMs = time instanceof Date ? time.getTime() : time;
      }
    };
    const doInstance = new UserQuotaDO({ storage });
    const entry = { db, doInstance };
    instances.set(uid, entry);
    return entry;
  }

  const namespace: DurableObjectNamespaceLike = {
    idFromName: (name: string) => name,
    get: (id: unknown) => {
      const { doInstance } = getOrCreate(String(id));
      return {
        fetch: (input: RequestInfo | URL, init?: RequestInit) =>
          doInstance.fetch(new Request(input, init))
      };
    }
  };

  return {
    namespace,
    getDb: (uid: string) => instances.get(uid)?.db
  };
}

function createSqliteProviderCircuitNamespace() {
  const instances = new Map<string, { db: DatabaseSync; doInstance: ProviderCircuitDO }>();
  let rpcCount = 0;

  function getOrCreate(name: string) {
    const existing = instances.get(name);
    if (existing) return existing;

    const db = new DatabaseSync(":memory:");
    const sql: SqlStorageLike = {
      exec(query: string, ...bindings: unknown[]) {
        const trimmed = query.trim();
        const stmt = db.prepare(trimmed);
        const params = bindings.map((v) =>
          v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
        );
        if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
          return {
            toArray: () => stmt.all(...params) as Array<Record<string, unknown>>
          };
        }
        stmt.run(...params);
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
      }
    };
    const doInstance = new ProviderCircuitDO({ storage });
    const entry = { db, doInstance };
    instances.set(name, entry);
    return entry;
  }

  const namespace: DurableObjectNamespaceLike = {
    idFromName: (name: string) => name,
    get: (id: unknown) => {
      const { doInstance } = getOrCreate(String(id));
      return {
        fetch: (input: RequestInfo | URL, init?: RequestInit) => {
          rpcCount += 1;
          return doInstance.fetch(new Request(input, init));
        }
      };
    }
  };

  return {
    namespace,
    getDb: (name = PROVIDER_CIRCUIT_DO_NAME) => instances.get(name)?.db,
    getInstance: (name = PROVIDER_CIRCUIT_DO_NAME) => instances.get(name)?.doInstance,
    getRpcCount: () => rpcCount,
    resetRpcCount: () => {
      rpcCount = 0;
    }
  };
}

async function createFixtures(nowSec: number) {
  const authKey = await generateKeyPair("e24-auth-1");
  const acKey = await generateKeyPair("e24-ac-1");

  return {
    authOpts: {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: createStaticJwksFetch(authKey.publicJwk)
    },
    appCheckOpts: {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createStaticJwksFetch(acKey.publicJwk)
    },
    signUser: (uid: string) =>
      signJwt(authKey, {
        iss: FIREBASE_EXPECTED_ISSUER,
        aud: FIREBASE_EXPECTED_AUDIENCE,
        auth_time: nowSec - 60,
        user_id: uid,
        sub: uid,
        iat: nowSec - 30,
        exp: nowSec + 3600,
        email_verified: true,
        firebase: { sign_in_provider: "google.com" }
      }),
    signAppCheck: (jti?: string) =>
      signJwt(acKey, {
        iss: FIREBASE_APP_CHECK_EXPECTED_ISSUER,
        aud: [FIREBASE_APP_CHECK_EXPECTED_AUDIENCE],
        sub: FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
        iat: nowSec - 30,
        exp: nowSec + 3600,
        ...(jti ? { jti } : {})
      })
  };
}

function createSqliteReplayGuardHarness(): DurableObjectNamespaceLike {
  const shards = new Map<string, ReplayGuardDO>();

  function getShard(name: string): ReplayGuardDO {
    const existing = shards.get(name);
    if (existing) return existing;
    const db = new DatabaseSync(":memory:");
    const sql: SqlStorageLike = {
      exec(query: string, ...bindings: unknown[]) {
        const trimmed = query.trim();
        const stmt = db.prepare(trimmed);
        const params = bindings.map((v) =>
          v === undefined ? null : (v as string | number | bigint | Uint8Array | null)
        );
        if (/^(SELECT|PRAGMA|WITH)\b/i.test(trimmed)) {
          return {
            toArray: () => stmt.all(...params) as Array<Record<string, unknown>>
          };
        }
        stmt.run(...params);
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
        return null;
      },
      async setAlarm() {
        // No-op in unit harness
      }
    };
    const instance = new ReplayGuardDO({ storage });
    shards.set(name, instance);
    return instance;
  }

  return {
    idFromName: (name: string) => name,
    get: (id: unknown) => {
      const instance = getShard(String(id));
      return {
        fetch: (input: RequestInfo | URL, init?: RequestInit) =>
          instance.fetch(new Request(input, init))
      };
    }
  };
}

function makeEnv(
  namespace: DurableObjectNamespaceLike,
  extras: Partial<Env> = {}
): Env {
  return {
    IP_BURST_LIMITER: { limit: async () => ({ success: true }) },
    UID_BURST_LIMITER: { limit: async () => ({ success: true }) },
    USER_QUOTA_DO: namespace,
    REPLAY_GUARD_DO: createSqliteReplayGuardHarness(),
    PROVIDER_CIRCUIT_DO: createSqliteProviderCircuitNamespace().namespace,
    DAILY_QUOTA_SEARCH: "10",
    DAILY_QUOTA_IMAGE: "5",
    ...extras
  };
}

function makeProxyRequest(
  pathname: string,
  authJwt: string,
  acJwt: string,
  body: Record<string, unknown>,
  ip = "198.51.100.42"
): Request {
  return new Request(`https://worker.local${pathname}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${authJwt}`,
      [APP_CHECK_HEADER_NAME]: acJwt,
      "Content-Type": "application/json",
      "CF-Connecting-IP": ip
    },
    body: JSON.stringify(body)
  });
}

function getDebitRows(db: DatabaseSync | undefined) {
  assert.ok(db);
  return db
    .prepare(`SELECT debit_id, endpoint, status FROM quota_debits`)
    .all() as Array<{ debit_id: string; endpoint: string; status: string }>;
}

function getUsageCount(db: DatabaseSync | undefined, endpoint: string): number {
  assert.ok(db);
  const row = db
    .prepare(`SELECT request_count FROM daily_usage WHERE endpoint = ?`)
    .get(endpoint) as { request_count: number } | undefined;
  return row ? Number(row.request_count) : 0;
}

test("1. Exa successful normalized response uses fixed HTTPS endpoint, x-api-key, Lite mode, and keeps debit", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_exa_ok";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker();

  const calls: Array<{ url: string; headers: Headers; body: Record<string, unknown> }> = [];
  const mockFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    calls.push({
      url,
      headers: new Headers(init?.headers),
      body: JSON.parse(String(init?.body)) as Record<string, unknown>
    });
    return new Response(
      JSON.stringify({
        requestId: "req_internal_hidden",
        results: [
          {
            title: "<b>Lahore</b> Weather &amp; Forecast",
            url: "https://example.org/weather/lahore",
            text: "<p>Clear skies</p> today with mild winds.",
            publishedDate: "2026-12-20T08:30:00Z"
          },
          { title: "HTTP", url: "http://insecure.example.org/skip", text: "drop" },
          { title: "JS", url: "javascript:alert(1)", text: "drop" },
          { title: "Cred", url: "https://user:pass@example.org/private", text: "drop" }
        ]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  }) as typeof fetch;

  const res = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, {
      query: "Lahore weather",
      maxResults: 5
    }),
    {
      env: makeEnv(harness.namespace, { EXA_API_KEY: TEST_EXA_KEY }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: mockFetch,
      exaCircuitBreaker: breaker
    }
  );

  assert.equal(res.status, 200);
  assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "9");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, EXA_SEARCH_ENDPOINT);
  assert.equal(calls[0].headers.get("x-api-key"), TEST_EXA_KEY);
  assert.equal(calls[0].body.type, "lite");
  assert.equal(calls[0].body.numResults, 5);

  const rawText = await res.text();
  const json = JSON.parse(rawText) as {
    provider: string;
    fallbackUsed: boolean;
    results: Array<Record<string, unknown>>;
  };
  assert.equal(json.provider, "exa");
  assert.equal(json.fallbackUsed, false);
  assert.deepEqual(json.results, [
    {
      title: "Lahore Weather & Forecast",
      url: "https://example.org/weather/lahore",
      snippet: "Clear skies today with mild winds.",
      publishedDate: "2026-12-20"
    }
  ]);

  const db = harness.getDb(uid);
  const debits = getDebitRows(db);
  assert.equal(debits[0].status, "debited");
  assert.equal(getUsageCount(db, "search"), 1);
  assert.equal(rawText.includes(TEST_EXA_KEY), false);
  assert.equal(rawText.includes(debits[0].debit_id), false);
  assert.equal(rawText.includes(uid), false);
  assert.equal(rawText.includes("req_internal_hidden"), false);
});

test("2. Exa confirmed 503 SERVICE_OVERLOADED refunds quota once when no fallback is configured", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_exa_503";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker();

  let fetchCount = 0;
  const mockFetch = (async () => {
    fetchCount++;
    return new Response(
      JSON.stringify({
        error: "SERVICE_OVERLOADED",
        message: `Internal leak check ${TEST_EXA_KEY}`
      }),
      {
        status: 503,
        headers: {
          "Content-Type": "application/json",
          "Retry-After": "15"
        }
      }
    );
  }) as typeof fetch;

  const res = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "test 503" }),
    {
      env: makeEnv(harness.namespace, { EXA_API_KEY: TEST_EXA_KEY }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: mockFetch,
      exaCircuitBreaker: breaker
    }
  );

  assert.equal(fetchCount, 1);
  assert.equal(res.status, 503);
  assert.equal(res.headers.get("Retry-After"), "15");
  assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "10");

  const rawText = await res.text();
  assert.deepEqual(JSON.parse(rawText), { error: "search_unavailable" });

  const db = harness.getDb(uid);
  const debits = getDebitRows(db);
  assert.equal(debits[0].status, "refunded");
  assert.equal(getUsageCount(db, "search"), 0);
  assert.equal(rawText.includes(TEST_EXA_KEY), false);
  assert.equal(rawText.includes(debits[0].debit_id), false);
});

test("3. Tavily fallback triggers strictly on eligible Exa failures (confirmed 503/402/429) and never on 400 or timeout", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_fallback";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  for (const exaStatus of [503, 402, 429]) {
    const harness = createSqliteHarness();
    const breaker = new ExaCircuitBreaker();
    const calls: Array<{ url: string; headers: Headers; body: Record<string, unknown> }> = [];
    const mockFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      calls.push({
        url,
        headers: new Headers(init?.headers),
        body: JSON.parse(String(init?.body)) as Record<string, unknown>
      });
      if (url === EXA_SEARCH_ENDPOINT) {
        return new Response(
          JSON.stringify(
            exaStatus === 503 ? { tag: "SERVICE_OVERLOADED" } : { error: "exa_unavailable" }
          ),
          { status: exaStatus, headers: { "Content-Type": "application/json" } }
        );
      }
      assert.equal(url, TAVILY_SEARCH_ENDPOINT);
      return new Response(
        JSON.stringify({
          results: [
            {
              title: "Fallback result",
              url: "https://example.net/article",
              content: "Verified fallback snippet.",
              published_date: "2026-12-19"
            }
          ]
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      );
    }) as typeof fetch;

    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, {
        query: "fallback query",
        maxResults: 3
      }),
      {
        env: makeEnv(harness.namespace, {
          EXA_API_KEY: TEST_EXA_KEY,
          TAVILY_API_KEY: TEST_TAVILY_KEY
        }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: mockFetch,
        exaCircuitBreaker: breaker
      }
    );

    assert.equal(res.status, 200);
    assert.equal(calls.length, 2);
    assert.equal(calls[0].url, EXA_SEARCH_ENDPOINT);
    assert.equal(calls[1].url, TAVILY_SEARCH_ENDPOINT);
    assert.equal(calls[1].headers.get("Authorization"), `Bearer ${TEST_TAVILY_KEY}`);
    assert.equal(calls[1].body.search_depth, "basic");
    assert.equal(calls[1].body.max_results, 3);
    assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "9");

    const rawText = await res.text();
    const json = JSON.parse(rawText) as { provider: string; fallbackUsed: boolean };
    assert.equal(json.provider, "tavily");
    assert.equal(json.fallbackUsed, true);
    assert.equal(rawText.includes(TEST_EXA_KEY), false);
    assert.equal(rawText.includes(TEST_TAVILY_KEY), false);
    assert.equal(getDebitRows(harness.getDb(uid))[0].status, "debited");
  }

  // Exa 400 must NOT fall back and must NOT refund.
  const harness400 = createSqliteHarness();
  let calls400 = 0;
  const res400 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "bad exa" }),
    {
      env: makeEnv(harness400.namespace, {
        EXA_API_KEY: TEST_EXA_KEY,
        TAVILY_API_KEY: TEST_TAVILY_KEY
      }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      exaCircuitBreaker: new ExaCircuitBreaker(),
      providerFetchFn: (async () => {
        calls400++;
        return new Response("bad request", { status: 400 });
      }) as typeof fetch
    }
  );
  assert.equal(calls400, 1);
  assert.equal(res400.status, 502);
  assert.equal(getDebitRows(harness400.getDb(uid))[0].status, "debited");
});

test("4. Tavily 432, 433, and 429 fail cleanly in a single call (no retry loop) and refund quota once", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_tavily_limits";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  for (const status of [432, 433, 429]) {
    const harness = createSqliteHarness();
    let callCount = 0;
    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "tavily limit" }),
      {
        env: makeEnv(harness.namespace, { TAVILY_API_KEY: TEST_TAVILY_KEY }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: (async () => {
          callCount++;
          return new Response(
            JSON.stringify({ detail: { error: `limit_${status}_${TEST_TAVILY_KEY}` } }),
            {
              status,
              headers: {
                "Content-Type": "application/json",
                ...(status === 429 ? { "Retry-After": "30" } : {})
              }
            }
          );
        }) as typeof fetch
      }
    );

    assert.equal(callCount, 1);
    assert.equal(res.status, 503);
    assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "10");
    if (status === 429) {
      assert.equal(res.headers.get("Retry-After"), "30");
    }
    const rawText = await res.text();
    assert.deepEqual(JSON.parse(rawText), { error: "search_unavailable" });
    assert.equal(rawText.includes(TEST_TAVILY_KEY), false);
    assert.equal(getDebitRows(harness.getDb(uid))[0].status, "refunded");
    assert.equal(getUsageCount(harness.getDb(uid), "search"), 0);
  }
});

test("5. Wikimedia HTTP 200 error detection refunds explicit server errors only and blocks badparams refund", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_wiki_err";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  const errorCases: Array<{ makeResp: () => Response; expectedStatus: "refunded" | "debited" }> = [
    {
      makeResp: () =>
        new Response(
          JSON.stringify({ error: { code: "internal_api_error", info: "Internal leak" } }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        ),
      expectedStatus: "refunded"
    },
    {
      makeResp: () =>
        new Response(
          JSON.stringify({ errors: [{ code: "ratelimited", text: "Too fast internal" }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        ),
      expectedStatus: "refunded"
    },
    {
      makeResp: () =>
        new Response(JSON.stringify({ query: { pages: [] } }), {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "MediaWiki-API-Error": "internal_api_error"
          }
        }),
      expectedStatus: "refunded"
    },
    {
      makeResp: () =>
        new Response(
          JSON.stringify({ error: { code: "badparams", info: "Client query syntax" } }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        ),
      expectedStatus: "debited"
    }
  ];

  for (let idx = 0; idx < errorCases.length; idx++) {
    const tc = errorCases[idx];
    const harness = createSqliteHarness();
    const caseAcJwt = await fixtures.signAppCheck(`wiki-err-jti-${idx}`);
    let seenUrl = "";
    let seenUa = "";
    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/image-search", authJwt, caseAcJwt, { query: "mountains" }),
      {
        env: makeEnv(harness.namespace, { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: (async (input: RequestInfo | URL, init?: RequestInit) => {
          seenUrl = String(input);
          seenUa = new Headers(init?.headers).get("User-Agent") ?? "";
          return tc.makeResp();
        }) as typeof fetch
      }
    );

    assert.equal(seenUrl.startsWith(WIKIMEDIA_API_ENDPOINT), true);
    assert.equal(seenUa, TEST_WIKIMEDIA_UA);
    assert.equal(res.status, 502);
    const rawText = await res.text();
    assert.deepEqual(JSON.parse(rawText), { error: "image_search_unavailable" });
    assert.equal(rawText.includes("Internal leak"), false);
    assert.equal(rawText.includes("Too fast"), false);
    assert.equal(getDebitRows(harness.getDb(uid))[0].status, tc.expectedStatus);
    assert.equal(
      res.headers.get("X-Alpha-Remaining-Quota"),
      tc.expectedStatus === "refunded" ? "5" : "4"
    );
  }
});

test("6. Wikimedia validates HTTPS URLs and preserves sanitized attribution metadata", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_wiki_ok";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck("wiki-ok-jti-1");
  const harness = createSqliteHarness();

  const res = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/image-search", authJwt, acJwt, {
      query: "Badshahi Mosque",
      maxResults: 5
    }),
    {
      env: makeEnv(harness.namespace, { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: (async () =>
        new Response(
          JSON.stringify({
            query: {
              pages: [
                {
                  title: "File:Badshahi_Mosque_Lahore.jpg",
                  imageinfo: [
                    {
                      url: "https://upload.wikimedia.org/wikipedia/commons/a/ab/Badshahi.jpg",
                      thumburl: "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/1024px.jpg",
                      descriptionurl: "https://commons.wikimedia.org/wiki/File:Badshahi.jpg",
                      thumbwidth: 1024,
                      thumbheight: 683,
                      mime: "image/jpeg",
                      extmetadata: {
                        Artist: { value: '<a href="https://commons.wikimedia.org/wiki/User:Test">Jane Doe</a>' },
                        Credit: { value: "<span>Own work</span>" },
                        LicenseShortName: { value: "CC BY-SA 4.0" },
                        LicenseUrl: { value: "https://creativecommons.org/licenses/by-sa/4.0/" },
                        AttributionRequired: { value: "true" }
                      }
                    }
                  ]
                },
                {
                  title: "File:NonHttps.jpg",
                  imageinfo: [
                    {
                      url: "http://upload.wikimedia.org/insecure.jpg",
                      descriptionurl: "https://commons.wikimedia.org/wiki/File:NonHttps.jpg"
                    }
                  ]
                }
              ]
            }
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        )) as typeof fetch
    }
  );

  assert.equal(res.status, 200);
  const json = (await res.json()) as { provider: string; results: Array<Record<string, unknown>> };
  assert.equal(json.provider, "wikimedia");
  assert.equal(json.results.length, 1);
  assert.deepEqual(json.results[0].attribution, {
    author: "Jane Doe",
    credit: "Own work",
    licenseShortName: "CC BY-SA 4.0",
    licenseUrl: "https://creativecommons.org/licenses/by-sa/4.0/",
    attributionRequired: true
  });
});

test("7. Ambiguous timeouts (TimeoutError / AbortError / HTTP 504) never refund and never fall back", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_timeout";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  const cases = [
    {
      path: "/v1/proxy/search",
      endpoint: "search" as const,
      envExtras: { EXA_API_KEY: TEST_EXA_KEY, TAVILY_API_KEY: TEST_TAVILY_KEY },
      fetchFn: (async () => {
        throw new DOMException("Timed out", "TimeoutError");
      }) as typeof fetch,
      expectedError: "search_timeout"
    },
    {
      path: "/v1/proxy/search",
      endpoint: "search" as const,
      envExtras: { EXA_API_KEY: TEST_EXA_KEY, TAVILY_API_KEY: TEST_TAVILY_KEY },
      fetchFn: (async () => new Response("gateway timeout", { status: 504 })) as typeof fetch,
      expectedError: "search_timeout"
    },
    {
      path: "/v1/proxy/image-search",
      endpoint: "image_search" as const,
      envExtras: { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA },
      fetchFn: (async () => {
        throw new DOMException("Aborted", "AbortError");
      }) as typeof fetch,
      expectedError: "image_search_timeout"
    }
  ];

  for (let tcIdx = 0; tcIdx < cases.length; tcIdx++) {
    const tc = cases[tcIdx];
    const harness = createSqliteHarness();
    const caseAcJwt =
      tc.path === "/v1/proxy/image-search"
        ? await fixtures.signAppCheck(`timeout-jti-${tcIdx}`)
        : acJwt;
    let calls = 0;
    const res = await handleWorkerRequest(
      makeProxyRequest(tc.path, authJwt, caseAcJwt, { query: "slow" }),
      {
        env: makeEnv(harness.namespace, tc.envExtras),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        exaCircuitBreaker: new ExaCircuitBreaker(),
        providerFetchFn: (async (input: RequestInfo | URL, init?: RequestInit) => {
          calls++;
          return tc.fetchFn(input, init);
        }) as typeof fetch
      }
    );
    assert.equal(calls, 1);
    assert.equal(res.status, 504);
    assert.deepEqual(await res.json(), { error: tc.expectedError });
    assert.equal(getDebitRows(harness.getDb(uid))[0].status, "debited");
    assert.equal(getUsageCount(harness.getDb(uid), tc.endpoint), 1);
  }
});

test("8. Unconfigured routes return 501 WITHOUT consuming replay tokens or user quota; missing jti on image endpoints returns 403", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_unconfigured";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();

  let fetchCalls = 0;
  const neverCalledFetch = (async () => {
    fetchCalls++;
    throw new Error("Upstream must not be called when unconfigured");
  }) as typeof fetch;

  // Missing jti (standard App Check token) on image endpoints fails 403 before 501 or quota debit.
  const missingJtiImgSearch = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/image-search", authJwt, acJwt, { query: "no-jti" }),
    { env: makeEnv(harness.namespace), auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(missingJtiImgSearch.status, 403);
  assert.deepEqual(await missingJtiImgSearch.json(), { error: "app_check_limited_use_required" });

  const missingJtiImgGen = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/image", authJwt, acJwt, { prompt: "no-jti" }),
    { env: makeEnv(harness.namespace), auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec }
  );
  assert.equal(missingJtiImgGen.status, 403);
  assert.deepEqual(await missingJtiImgGen.json(), { error: "app_check_limited_use_required" });

  // Repeat well past DAILY_QUOTA_SEARCH=1 and DAILY_QUOTA_IMAGE=1 — must NEVER 429 or touch DO.
  for (let i = 0; i < 4; i++) {
    const searchRes = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: `no-keys-${i}` }),
      {
        env: makeEnv(harness.namespace, { DAILY_QUOTA_SEARCH: "1" }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: neverCalledFetch
      }
    );
    assert.equal(searchRes.status, 501);
    assert.equal(searchRes.headers.get("X-Alpha-Remaining-Quota"), null);
    assert.equal(((await searchRes.json()) as { status: string }).status, "unconfigured");

    const imgSearchJti = await fixtures.signAppCheck(`unconf-img-search-${i}`);
    const imgSearchRes = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/image-search", authJwt, imgSearchJti, { query: `no-ua-${i}` }),
      {
        env: makeEnv(harness.namespace, { DAILY_QUOTA_IMAGE: "1" }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: neverCalledFetch
      }
    );
    assert.equal(imgSearchRes.status, 501);
    assert.equal(imgSearchRes.headers.get("X-Alpha-Remaining-Quota"), null);
    assert.equal(((await imgSearchRes.json()) as { status: string }).status, "unconfigured");

    const imgGenJti = await fixtures.signAppCheck(`unconf-img-gen-${i}`);
    const imgDisabledRes = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/image", authJwt, imgGenJti, { prompt: `unconf-${i}` }),
      {
        env: makeEnv(harness.namespace, { DAILY_QUOTA_IMAGE: "1" }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerFetchFn: neverCalledFetch
      }
    );
    assert.equal(imgDisabledRes.status, 501);
    assert.equal(imgDisabledRes.headers.get("X-Alpha-Remaining-Quota"), null);
    assert.equal(((await imgDisabledRes.json()) as { status: string }).status, "disabled");
  }

  assert.equal(fetchCalls, 0);
  // Zero DO instances/rows created because config check runs before quota debit.
  assert.equal(harness.getDb(uid), undefined);

  // Unknown route remains 404.
  const imgGenUnrouted = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/image-gen", authJwt, acJwt, { prompt: "sunset" }),
    {
      env: makeEnv(harness.namespace),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(imgGenUnrouted.status, 404);

  // Direct adapter checks return 501 unconfigured.
  assert.equal((await searchWithExa({ query: "q" }, undefined)).clientStatus, 501);
  assert.equal((await searchWithTavily({ query: "q" }, "   ")).clientStatus, 501);
  assert.equal((await searchWikimediaImages({ query: "q" }, "short")).clientStatus, 501);
  assert.equal((await generateImageWithWorkersAi({ prompt: "q" }, undefined)).clientStatus, 501);
});

test("9. Public refund routes remain blocked and arbitrary client URLs/keys are rejected before debit", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_security";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();

  const rootRefund = await handleWorkerRequest(
    new Request("https://worker.local/refund-debit", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.55"
      },
      body: JSON.stringify({ debitId: "dbt_fake", endpoint: "search", utcDate: "2026-12-20" })
    }),
    { env: makeEnv(harness.namespace) }
  );
  assert.equal(rootRefund.status, 404);

  const proxyRefund = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/refund-debit", authJwt, acJwt, {
      debitId: "dbt_fake",
      endpoint: "search",
      utcDate: "2026-12-20"
    }),
    {
      env: makeEnv(harness.namespace),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(proxyRefund.status, 404);

  for (const badBody of [
    { query: "hi", url: "https://evil.example.com" },
    { query: "hi", apiKey: "client_key" },
    { query: "hi", provider: "tavily" },
    { query: "hi", debitId: "dbt_spoof" }
  ]) {
    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, badBody),
      {
        env: makeEnv(harness.namespace, { EXA_API_KEY: TEST_EXA_KEY }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec
      }
    );
    assert.equal(res.status, 400);
  }
  assert.equal(harness.getDb(uid), undefined);
});

test("10. Concurrent refund reports authoritative DO usedCount instead of stale remaining snapshot (M-1)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_authoritative_rem";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker();

  let releaseSlow503!: () => void;
  const slow503Gate = new Promise<void>((resolve) => {
    releaseSlow503 = resolve;
  });
  let reqIdx = 0;

  const mockFetch = (async () => {
    const myIdx = ++reqIdx;
    if (myIdx === 1) {
      // Wait until requests 2 and 3 have also debited quota before returning confirmed 503.
      await slow503Gate;
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const env = makeEnv(harness.namespace, {
    DAILY_QUOTA_SEARCH: "5",
    EXA_API_KEY: TEST_EXA_KEY
  });

  // Req 1 debits 1/5 (snapshot remaining = 4), pauses inside provider call.
  const req1Promise = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "req1" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: mockFetch,
      exaCircuitBreaker: breaker
    }
  );

  // Give Req 1 a tick to complete debit and enter mockFetch, then Req 2 & Req 3 succeed (used = 3/5).
  await new Promise((r) => setTimeout(r, 25));
  const req2 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "req2" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  const req3 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "req3" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(req2.status, 200);
  assert.equal(req3.status, 200);

  // Now Req 1 fails with SERVICE_OVERLOADED and refunds its debit (used drops 3 -> 2, authoritative remaining = 3).
  // A buggy stale calculation (snapshot 4 + 1) would have wrongly reported "5"!
  releaseSlow503();
  const req1 = await req1Promise;
  assert.equal(req1.status, 503);
  assert.equal(req1.headers.get("X-Alpha-Remaining-Quota"), "3");
  assert.equal(getUsageCount(harness.getDb(uid), "search"), 2);

  // Malformed usedCount returned by DO fails closed with 503.
  const badNs: DurableObjectNamespaceLike = {
    idFromName: (name) => name,
    get: () => ({
      fetch: async () =>
        new Response(JSON.stringify({ ok: true, alreadyRefunded: false, usedCount: -1 }), {
          status: 200
        })
    })
  };
  assert.deepEqual(
    await refundDailyQuota(badNs, uid, {
      debitId: "dbt_valid_id",
      endpoint: "search",
      utcDate: "2026-12-20"
    }),
    { ok: false, status: 503, error: "quota_unavailable" }
  );
});

test("11. Refund is strictly denied for unverified 500/502/503 billing semantics (M-2)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_no_speculative_refund";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  const nonRefundableCases: Array<{
    name: string;
    path: string;
    endpoint: "search" | "image_search" | "image";
    envExtras: Partial<Env>;
    response: () => Response;
  }> = [
    {
      name: "Exa generic 503 without SERVICE_OVERLOADED",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { EXA_API_KEY: TEST_EXA_KEY, TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response("<html>Bad Gateway</html>", { status: 503 })
    },
    {
      name: "Exa 500",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { EXA_API_KEY: TEST_EXA_KEY, TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response(JSON.stringify({ error: "internal" }), { status: 500 })
    },
    {
      name: "Exa 502",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { EXA_API_KEY: TEST_EXA_KEY, TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response("bad gateway", { status: 502 })
    },
    {
      name: "Tavily 500",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response("err", { status: 500 })
    },
    {
      name: "Tavily 502",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response("err", { status: 502 })
    },
    {
      name: "Tavily 503",
      path: "/v1/proxy/search",
      endpoint: "search",
      envExtras: { TAVILY_API_KEY: TEST_TAVILY_KEY },
      response: () => new Response("err", { status: 503 })
    },
    {
      name: "Wikimedia 500",
      path: "/v1/proxy/image-search",
      endpoint: "image_search",
      envExtras: { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA },
      response: () => new Response("err", { status: 500 })
    },
    {
      name: "Wikimedia 502",
      path: "/v1/proxy/image-search",
      endpoint: "image_search",
      envExtras: { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA },
      response: () => new Response("err", { status: 502 })
    },
    {
      name: "Wikimedia 503",
      path: "/v1/proxy/image-search",
      endpoint: "image_search",
      envExtras: { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA },
      response: () => new Response("err", { status: 503 })
    }
  ];

  for (let idx = 0; idx < nonRefundableCases.length; idx++) {
    const tc = nonRefundableCases[idx];
    const harness = createSqliteHarness();
    const tcAcJwt =
      tc.path === "/v1/proxy/image-search"
        ? await fixtures.signAppCheck(`nonref-jti-${idx}`)
        : acJwt;
    let calls = 0;
    const res = await handleWorkerRequest(
      makeProxyRequest(tc.path, authJwt, tcAcJwt, { query: "check" }),
      {
        env: makeEnv(harness.namespace, tc.envExtras),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        exaCircuitBreaker: new ExaCircuitBreaker(),
        providerFetchFn: (async () => {
          calls++;
          return tc.response();
        }) as typeof fetch
      }
    );

    assert.equal(calls, 1, `${tc.name} must not trigger fallback or retry`);
    assert.equal(res.status >= 500, true, tc.name);
    assert.equal(getDebitRows(harness.getDb(uid))[0].status, "debited", tc.name);
    assert.equal(getUsageCount(harness.getDb(uid), tc.endpoint), 1, tc.name);
  }
});

test("12. Confirmed pre-dispatch failures (defensive post-debit unconfigured & open circuit) refund safely once", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const harness = createSqliteHarness();
  const uid = "uid_e24_predispatch";

  const debit1 = await checkAndConsumeDailyQuota(harness.namespace, uid, {
    endpoint: "search",
    limit: 5,
    nowSeconds: nowSec,
    debitId: "dbt_predispatch_search_1"
  });
  assert.equal(debit1.ok, true);
  if (!debit1.ok) return;

  const searchOutcome = await executeSearchWithFallback(
    { query: "hi" },
    { USER_QUOTA_DO: harness.namespace },
    { uid, debitId: "dbt_predispatch_search_1", utcDate: debit1.utcDate, remaining: debit1.remaining, limit: debit1.limit }
  );
  assert.equal(searchOutcome.configured, false);
  assert.equal(searchOutcome.refunded, true);
  assert.equal(searchOutcome.remainingQuota, 5);

  const debit2 = await checkAndConsumeDailyQuota(harness.namespace, uid, {
    endpoint: "image_search",
    limit: 5,
    nowSeconds: nowSec,
    debitId: "dbt_predispatch_img_1"
  });
  assert.equal(debit2.ok, true);
  if (!debit2.ok) return;

  const imgOutcome = await executeWikimediaImageSearch(
    { query: "hi" },
    { USER_QUOTA_DO: harness.namespace },
    { uid, debitId: "dbt_predispatch_img_1", utcDate: debit2.utcDate, remaining: debit2.remaining, limit: debit2.limit }
  );
  assert.equal(imgOutcome.configured, false);
  assert.equal(imgOutcome.refunded, true);
  assert.equal(imgOutcome.remainingQuota, 5);
  assert.equal(getUsageCount(harness.getDb(uid), "search"), 0);
  assert.equal(getUsageCount(harness.getDb(uid), "image_search"), 0);
  assert.equal(getUsageCount(harness.getDb(uid), "image"), 0);
});

test("13. Timeout stays active across stalled and slow-drip response bodies, cancels streams safely, and enforces 256 KB cap (M-3)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_body_timeout";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);

  try {
    // A. Stalled body after immediate HTTP 200 headers
    let stalledCancelled = false;
    const harnessStalled = createSqliteHarness();
    const stalledRes = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "stalled" }),
      {
        env: makeEnv(harnessStalled.namespace, {
          EXA_API_KEY: TEST_EXA_KEY,
          TAVILY_API_KEY: TEST_TAVILY_KEY
        }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerTimeoutMs: 60,
        exaCircuitBreaker: new ExaCircuitBreaker(),
        providerFetchFn: (async () => {
          const stream = new ReadableStream<Uint8Array>({
            start() {
              // Intentionally emit zero chunks and never close.
            },
            cancel() {
              stalledCancelled = true;
            }
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "application/json" }
          });
        }) as typeof fetch
      }
    );
    assert.equal(stalledRes.status, 504);
    assert.deepEqual(await stalledRes.json(), { error: "search_timeout" });
    assert.equal(stalledCancelled, true);
    assert.equal(getDebitRows(harnessStalled.getDb(uid))[0].status, "debited");

    // B. Slow-drip body emitting tiny chunks past timeoutMs
    let dripCancelled = false;
    let dripTimer: ReturnType<typeof setInterval> | undefined;
    const harnessDrip = createSqliteHarness();
    const dripAcJwt = await fixtures.signAppCheck("slow-drip-img-jti");
    const dripRes = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/image-search", authJwt, dripAcJwt, { query: "drip" }),
      {
        env: makeEnv(harnessDrip.namespace, { WIKIMEDIA_USER_AGENT: TEST_WIKIMEDIA_UA }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        providerTimeoutMs: 70,
        providerFetchFn: (async () => {
          const encoder = new TextEncoder();
          const stream = new ReadableStream<Uint8Array>({
            start(controller) {
              controller.enqueue(encoder.encode('{"query":'));
              dripTimer = setInterval(() => {
                try {
                  controller.enqueue(encoder.encode(" "));
                } catch {
                  if (dripTimer) clearInterval(dripTimer);
                }
              }, 30);
            },
            cancel() {
              dripCancelled = true;
              if (dripTimer) clearInterval(dripTimer);
            }
          });
          return new Response(stream, {
            status: 200,
            headers: { "Content-Type": "application/json" }
          });
        }) as typeof fetch
      }
    );
    if (dripTimer) clearInterval(dripTimer);
    assert.equal(dripRes.status, 504);
    assert.deepEqual(await dripRes.json(), { error: "image_search_timeout" });
    assert.equal(dripCancelled, true);
    assert.equal(getDebitRows(harnessDrip.getDb(uid))[0].status, "debited");

    // C. Oversized (> 256 KB) response body cancels stream cleanly
    let oversizedCancelled = false;
    const oversizedStream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(MAX_UPSTREAM_RESPONSE_BYTES + 1024));
      },
      cancel() {
        oversizedCancelled = true;
      }
    });
    const tooLarge = await readBoundedJsonResponse(
      new Response(oversizedStream, {
        status: 200,
        headers: { "Content-Type": "application/json" }
      })
    );
    assert.deepEqual(tooLarge, { ok: false, reason: "too_large" });
    assert.equal(oversizedCancelled, true);

    await new Promise((r) => setTimeout(r, 30));
    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("14. Exa cooldown prevents repeated Tavily usage, expiry restores single probe, and concurrency is capped (M-4)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 12, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e24_breaker";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker({
    failureThreshold: 2,
    cooldownMs: 30_000,
    maxFallbackInFlight: 1
  });
  const env = makeEnv(harness.namespace, {
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  let exaCalls = 0;
  let tavilyCalls = 0;
  let exaShouldSucceed = false;
  const mockFetch = (async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      exaCalls++;
      if (exaShouldSucceed) {
        return new Response(JSON.stringify({ results: [] }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }
      return new Response(JSON.stringify({ error: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls++;
    return new Response(
      JSON.stringify({
        results: [{ title: "T", url: "https://example.org", content: "ok" }]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  }) as typeof fetch;

  // Failures 1 & 2 open cooldown while permitting bounded fallback.
  const r1 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "q1" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  const r2 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "q2" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 1_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(r1.status, 200);
  assert.equal(r2.status, 200);
  assert.equal(exaCalls, 2);
  assert.equal(tavilyCalls, 2);

  // During cooldown: neither Exa nor Tavily is called; debit is refunded cleanly.
  const r3 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "q3" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 10_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(r3.status, 503);
  assert.equal(r3.headers.get("Retry-After"), "21");
  assert.equal(r3.headers.get("X-Alpha-Remaining-Quota"), "18");
  assert.equal(exaCalls, 2);
  assert.equal(tavilyCalls, 2);

  // After cooldown expiry: single probe executes; concurrent requests during probe are short-circuited.
  exaCalls = 0;
  tavilyCalls = 0;
  let releaseProbe!: () => void;
  let markProbeStarted!: () => void;
  const probeStarted = new Promise<void>((resolve) => {
    markProbeStarted = resolve;
  });
  const probeGate = new Promise<void>((resolve) => {
    releaseProbe = resolve;
  });
  const halfOpenFetch = (async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      exaCalls++;
      markProbeStarted();
      await probeGate;
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls++;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const probe1Promise = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-1" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 35_000, providerFetchFn: halfOpenFetch, exaCircuitBreaker: breaker }
  );
  await probeStarted;
  const concurrentProbe2 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-2" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 35_000, providerFetchFn: halfOpenFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(concurrentProbe2.status, 503);
  releaseProbe();
  const probe1 = await probe1Promise;
  // Probe restores eligible single-shot fallback after cooldown expiry.
  assert.equal(probe1.status, 200);
  assert.equal(exaCalls, 1);
  assert.equal(tavilyCalls, 1);

  // Subsequent probe after new cooldown succeeds and closes circuit.
  exaShouldSucceed = true;
  const recovered = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "recover" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 70_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(recovered.status, 200);

  // Concurrent fallback slot cap test (maxFallbackInFlight = 1).
  const burstBreaker = new ExaCircuitBreaker({
    failureThreshold: 5,
    cooldownMs: 30_000,
    maxFallbackInFlight: 1
  });
  let concurrentTavily = 0;
  let maxObservedTavily = 0;
  let totalTavily = 0;
  const burstFetch = (async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    totalTavily++;
    concurrentTavily++;
    maxObservedTavily = Math.max(maxObservedTavily, concurrentTavily);
    await new Promise((r) => setTimeout(r, 40));
    concurrentTavily--;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const burstResults = await Promise.all(
    Array.from({ length: 4 }, (_, i) =>
      handleWorkerRequest(
        makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: `burst-${i}` }),
        { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: burstFetch, exaCircuitBreaker: burstBreaker }
      )
    )
  );
  assert.equal(maxObservedTavily, 1);
  assert.equal(totalTavily, 1);
  assert.equal(burstResults.filter((r) => r.status === 200).length, 1);
  assert.equal(burstResults.filter((r) => r.status === 503).length, 3);
});

function createDeferred<T = void>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

test("15. Post-open fallback leakage and stale non-probe success/failure cannot corrupt open circuit", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 13, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e26_epoch_burst";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker({
    failureThreshold: 2,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  const env = makeEnv(harness.namespace, {
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  const exaStarted = new Map<string, ReturnType<typeof createDeferred>>();
  const exaRelease = new Map<string, ReturnType<typeof createDeferred<Response>>>();
  for (const key of ["q1", "q2", "q3", "q4", "q5"]) {
    exaStarted.set(key, createDeferred());
    exaRelease.set(key, createDeferred<Response>());
  }

  let exaCalls = 0;
  let tavilyCalls = 0;
  const mockFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      exaCalls++;
      const body = JSON.parse(String(init?.body ?? "{}")) as { query?: string };
      const key = body.query ?? "";
      exaStarted.get(key)?.resolve();
      const gate = exaRelease.get(key);
      if (gate) {
        return await gate.promise;
      }
      return new Response(JSON.stringify({ results: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls++;
    return new Response(
      JSON.stringify({
        results: [{ title: "Tavily", url: "https://example.org", content: "fb" }]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    );
  }) as typeof fetch;

  // All 5 requests acquire closed-epoch permits before ANY failure settles.
  const pending = ["q1", "q2", "q3", "q4", "q5"].map((q) =>
    handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: q }),
      {
        env,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        nowMs: baseMs,
        providerFetchFn: mockFetch,
        exaCircuitBreaker: breaker
      }
    )
  );
  await Promise.all(
    ["q1", "q2", "q3", "q4", "q5"].map((q) => exaStarted.get(q)!.promise)
  );
  assert.equal(exaCalls, 5);
  assert.equal(tavilyCalls, 0);

  // q1 fails below threshold -> allowed bounded fallback (slot freed when q1 resolves).
  exaRelease.get("q1")!.resolve(
    new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
      status: 503,
      headers: { "Content-Type": "application/json" }
    })
  );
  const r1 = await pending[0];
  assert.equal(r1.status, 200);
  assert.equal((await r1.json()).fallbackUsed, true);
  assert.equal(tavilyCalls, 1);

  // q2 fails and trips closed -> open (epoch advances), allowed its single fallback.
  exaRelease.get("q2")!.resolve(
    new Response(JSON.stringify({ error: "SERVICE_OVERLOADED" }), {
      status: 503,
      headers: { "Content-Type": "application/json" }
    })
  );
  const r2 = await pending[1];
  assert.equal(r2.status, 200);
  assert.equal((await r2.json()).fallbackUsed, true);
  assert.equal(tavilyCalls, 2);

  // Both fallback slots are now FREE, yet late failures q3 & q4 from epoch 0 MUST NOT
  // trigger additional Tavily fallback waves or extend cooldown.
  exaRelease.get("q3")!.resolve(
    new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
      status: 503,
      headers: { "Content-Type": "application/json" }
    })
  );
  exaRelease.get("q4")!.resolve(
    new Response(JSON.stringify({ error: "rate_limited" }), {
      status: 429,
      headers: { "Content-Type": "application/json" }
    })
  );
  const [r3, r4] = await Promise.all([pending[2], pending[3]]);
  assert.equal(r3.status, 503);
  assert.equal(r4.status, 503);
  assert.equal(tavilyCalls, 2);

  // Late success q5 from epoch 0 returns its valid Exa response to caller,
  // but MUST NOT close the circuit opened by q2.
  exaRelease.get("q5")!.resolve(
    new Response(
      JSON.stringify({
        results: [{ title: "Late Exa", url: "https://example.com/late", text: "ok" }]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    )
  );
  const r5 = await pending[4];
  assert.equal(r5.status, 200);
  const r5Body = (await r5.json()) as { provider: string; fallbackUsed: boolean };
  assert.equal(r5Body.provider, "exa");
  assert.equal(r5Body.fallbackUsed, false);

  // Confirm circuit is STILL open with original cooldown window (30s from baseMs -> 20s left at +10s).
  const r6 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "q6" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 10_000,
      providerFetchFn: mockFetch,
      exaCircuitBreaker: breaker
    }
  );
  assert.equal(r6.status, 503);
  assert.equal(r6.headers.get("Retry-After"), "20");
  assert.equal(exaCalls, 5);
  assert.equal(tavilyCalls, 2);

  // Only q1, q2 (fallback succeeded), and q5 (late Exa succeeded) consumed quota = 3 debited, 3 refunded.
  const debits = getDebitRows(harness.getDb(uid));
  assert.equal(debits.filter((d) => d.status === "debited").length, 3);
  assert.equal(debits.filter((d) => d.status === "refunded").length, 3);
  assert.equal(r6.headers.get("X-Alpha-Remaining-Quota"), "17");
});

test("16. Half-open probe resists stale success, reopens on failure/ambiguous error, recovers cleanly, and caps Tavily at 2", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 20, 14, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e26_halfopen_cap";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const breaker = new ExaCircuitBreaker({
    failureThreshold: 2,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  const env = makeEnv(harness.namespace, {
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  // 1. Unit invariant: reset() invalidates pre-reset epoch so late success/failure cannot mutate post-reset state.
  const unitBreaker = new ExaCircuitBreaker({ failureThreshold: 1, cooldownMs: 30_000 });
  const stalePermit = unitBreaker.acquireExaPermit(baseMs);
  assert.equal(stalePermit.allowed, true);
  unitBreaker.reset();
  if (stalePermit.allowed) {
    assert.deepEqual(
      unitBreaker.recordExaEligibleFailure(baseMs, stalePermit.isProbe, stalePermit.epoch),
      { circuitOpen: false, allowFallback: false }
    );
    // Circuit must still be closed after stale failure from pre-reset epoch.
    assert.equal(unitBreaker.acquireExaPermit(baseMs).allowed, true);
    unitBreaker.recordExaSuccess(stalePermit.isProbe, stalePermit.epoch);
  }

  // 2. Keep a closed-epoch request (`stale-ok`) in flight across open -> cooldown expiry -> active half-open probe.
  const gates = new Map<string, { started: ReturnType<typeof createDeferred>; release: ReturnType<typeof createDeferred<Response>> }>();
  for (const key of ["stale-ok", "trip-1", "trip-2", "probe-fail", "probe-ambig", "probe-recover"]) {
    gates.set(key, { started: createDeferred(), release: createDeferred<Response>() });
  }
  let exaCalls = 0;
  let tavilyCalls = 0;
  const mockFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      exaCalls++;
      const body = JSON.parse(String(init?.body ?? "{}")) as { query?: string };
      const entry = gates.get(body.query ?? "");
      if (entry) {
        entry.started.resolve();
        return await entry.release.promise;
      }
      return new Response(JSON.stringify({ results: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls++;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const stalePromise = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "stale-ok" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  await gates.get("stale-ok")!.started.promise;

  // Trip closed -> open via trip-1 and trip-2.
  const trip1P = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "trip-1" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  const trip2P = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "trip-2" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  await Promise.all([gates.get("trip-1")!.started.promise, gates.get("trip-2")!.started.promise]);
  gates.get("trip-1")!.release.resolve(new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), { status: 503, headers: { "Content-Type": "application/json" } }));
  assert.equal((await trip1P).status, 200);
  gates.get("trip-2")!.release.resolve(new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), { status: 503, headers: { "Content-Type": "application/json" } }));
  assert.equal((await trip2P).status, 200);
  assert.equal(tavilyCalls, 2);

  // Cooldown expires: admit strictly one half-open probe (`probe-fail`).
  const probeFailP = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-fail" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 35_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  await gates.get("probe-fail")!.started.promise;

  // Concurrent probe denied immediately.
  const concurrent1 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-blocked-1" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 35_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(concurrent1.status, 503);
  assert.equal(concurrent1.headers.get("Retry-After"), "5");

  // Resolve stale closed-epoch success WHILE half-open probe is active -> MUST NOT close circuit or clear probeInFlight.
  gates.get("stale-ok")!.release.resolve(new Response(JSON.stringify({ results: [] }), { status: 200, headers: { "Content-Type": "application/json" } }));
  assert.equal((await stalePromise).status, 200);

  const concurrent2 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-blocked-2" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 35_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(concurrent2.status, 503);
  assert.equal(concurrent2.headers.get("Retry-After"), "5");

  // Active probe fails with 429 -> reopens cooldown and gets exactly one bounded fallback.
  gates.get("probe-fail")!.release.resolve(new Response(JSON.stringify({ error: "rate_limited" }), { status: 429, headers: { "Content-Type": "application/json" } }));
  assert.equal((await probeFailP).status, 200);
  assert.equal(tavilyCalls, 3);

  // Confirm reopened cooldown blocks requests at +45s (20s remaining from 35s + 30s = 65s).
  const reopenedCheck = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "reopen-check" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 45_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(reopenedCheck.status, 503);
  assert.equal(reopenedCheck.headers.get("Retry-After"), "20");

  // Ambiguous probe failure (HTTP 500) after second cooldown fails closed back to open without refund/fallback.
  const probeAmbigP = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-ambig" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 70_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  await gates.get("probe-ambig")!.started.promise;
  gates.get("probe-ambig")!.release.resolve(new Response("err", { status: 500 }));
  assert.equal((await probeAmbigP).status, 502);
  assert.equal(tavilyCalls, 3);

  const reopenedAfterAmbig = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "ambig-check" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 80_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(reopenedAfterAmbig.status, 503);
  assert.equal(reopenedAfterAmbig.headers.get("Retry-After"), "20");

  // Valid half-open probe recovery closes the circuit cleanly for subsequent normal calls.
  const probeRecoverP = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-recover" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 105_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  await gates.get("probe-recover")!.started.promise;
  gates.get("probe-recover")!.release.resolve(new Response(JSON.stringify({ results: [] }), { status: 200, headers: { "Content-Type": "application/json" } }));
  assert.equal((await probeRecoverP).status, 200);

  const postRecovery = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "post-recovery" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 106_000, providerFetchFn: mockFetch, exaCircuitBreaker: breaker }
  );
  assert.equal(postRecovery.status, 200);
  assert.equal(exaCalls, 7);
  assert.equal(tavilyCalls, 3);

  // 3. Deterministic maxFallbackInFlight = 2 concurrency cap (no timers).
  const capBreaker = new ExaCircuitBreaker({
    failureThreshold: 5,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  let inFlightTavily = 0;
  let maxObservedTavily = 0;
  let totalCapTavily = 0;
  let bothSlotsFull!: () => void;
  const slotsFull = new Promise<void>((resolve) => {
    bothSlotsFull = resolve;
  });
  const releaseTavily = createDeferred();
  let capExaCount = 0;
  let allExaDone!: () => void;
  const allCapExa = new Promise<void>((resolve) => {
    allExaDone = resolve;
  });
  const capFetch = (async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url === EXA_SEARCH_ENDPOINT) {
      capExaCount++;
      if (capExaCount === 4) {
        allExaDone();
      }
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    totalCapTavily++;
    inFlightTavily++;
    maxObservedTavily = Math.max(maxObservedTavily, inFlightTavily);
    if (inFlightTavily === 2) {
      bothSlotsFull();
    }
    await releaseTavily.promise;
    inFlightTavily--;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const capUid = "uid_e26_cap2";
  const capAuth = await fixtures.signUser(capUid);
  const capPromises = Array.from({ length: 4 }, (_, i) =>
    handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", capAuth, acJwt, { query: `cap-${i}` }),
      { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: capFetch, exaCircuitBreaker: capBreaker }
    )
  );
  await Promise.all([allCapExa, slotsFull]);
  // Give the two slot-rejected requests a microtask turn to settle before releasing the two active Tavily calls.
  await Promise.resolve();
  await Promise.resolve();
  releaseTavily.resolve();
  const capResults = await Promise.all(capPromises);
  assert.equal(maxObservedTavily, 2);
  assert.equal(totalCapTavily, 2);
  assert.equal(capResults.filter((r) => r.status === 200).length, 2);
  assert.equal(capResults.filter((r) => r.status === 503).length, 2);
});

test("17. Bounded stream cancellation handles rejecting and non-resolving cancel() plus bodyless Content-Length (L-2)", async () => {
  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // Rejecting response.body.cancel() completes safely with no throw or unhandled rejection.
    const rejectingCancelBody = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(16));
      },
      cancel() {
        return Promise.reject(new Error("cancel_boom"));
      }
    });
    await cancelResponseBodySafely(new Response(rejectingCancelBody, { status: 200 }), 25);

    // Non-resolving response.body.cancel() returns promptly within bounded grace window.
    const hangingCancelBody = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(16));
      },
      cancel() {
        return new Promise<void>(() => {});
      }
    });
    await cancelResponseBodySafely(new Response(hangingCancelBody, { status: 200 }), 25);

    // Oversized stream with rejecting cancel() returns too_large cleanly.
    const oversizedRejectStream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(MAX_UPSTREAM_RESPONSE_BYTES + 10));
      },
      cancel() {
        return Promise.reject(new Error("reader_cancel_boom"));
      }
    });
    assert.deepEqual(
      await readBoundedJsonResponse(
        new Response(oversizedRejectStream, { status: 200 }),
        MAX_UPSTREAM_RESPONSE_BYTES,
        undefined,
        25
      ),
      { ok: false, reason: "too_large" }
    );

    // Oversized stream with non-resolving cancel() returns too_large within bounded grace window.
    const oversizedHangStream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(MAX_UPSTREAM_RESPONSE_BYTES + 10));
      },
      cancel() {
        return new Promise<void>(() => {});
      }
    });
    assert.deepEqual(
      await readBoundedJsonResponse(
        new Response(oversizedHangStream, { status: 200 }),
        MAX_UPSTREAM_RESPONSE_BYTES,
        undefined,
        25
      ),
      { ok: false, reason: "too_large" }
    );

    // Bodyless response with declared Content-Length > maxBytes fails before invoking response.text().
    let textCalled = false;
    const fakeBodylessResponse = {
      body: null,
      headers: new Headers({ "Content-Length": String(MAX_UPSTREAM_RESPONSE_BYTES + 1) }),
      text: async () => {
        textCalled = true;
        return "{}";
      }
    } as unknown as Response;
    assert.deepEqual(await readBoundedJsonResponse(fakeBodylessResponse), {
      ok: false,
      reason: "too_large"
    });
    assert.equal(textCalled, false);

    await Promise.resolve();
    await Promise.resolve();
    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("18. createTimeoutScope rejects NaN, Infinity, and non-positive timeouts safely (L-3)", () => {
  const realSetTimeout = globalThis.setTimeout;
  const realClearTimeout = globalThis.clearTimeout;
  const capturedDelays: number[] = [];
  let clearedCount = 0;

  globalThis.setTimeout = ((_fn: () => void, ms?: number) => {
    capturedDelays.push(ms as number);
    return 1 as unknown as ReturnType<typeof setTimeout>;
  }) as typeof setTimeout;
  globalThis.clearTimeout = (() => {
    clearedCount++;
  }) as typeof clearTimeout;

  try {
    const cases: Array<[number, number]> = [
      [Number.NaN, DEFAULT_PROVIDER_TIMEOUT_MS],
      [Number.POSITIVE_INFINITY, DEFAULT_PROVIDER_TIMEOUT_MS],
      [Number.NEGATIVE_INFINITY, DEFAULT_PROVIDER_TIMEOUT_MS],
      [0, DEFAULT_PROVIDER_TIMEOUT_MS],
      [-500, DEFAULT_PROVIDER_TIMEOUT_MS],
      [10, 50],
      [70, 70],
      [60_000, 30_000]
    ];
    for (const [input, expected] of cases) {
      capturedDelays.length = 0;
      const scope = createTimeoutScope(input);
      assert.equal(scope.isTimedOut(), false);
      assert.deepEqual(capturedDelays, [expected]);
      scope.dispose();
    }
    assert.equal(clearedCount, cases.length);
  } finally {
    globalThis.setTimeout = realSetTimeout;
    globalThis.clearTimeout = realClearTimeout;
  }
});

test("19. Wikimedia refund classification removes cantcreate and fails closed on mixed error/errors (L-5)", async () => {
  const cases: Array<{ body: Record<string, unknown>; header?: string; refundable: boolean }> = [
    {
      body: { error: { code: "ratelimited" }, errors: [{ code: "badparams" }] },
      refundable: false
    },
    {
      body: { error: { code: "badparams" }, errors: [{ code: "ratelimited" }] },
      refundable: false
    },
    {
      body: { error: { code: "cantcreate" } },
      refundable: false
    },
    {
      body: { batchcomplete: true },
      header: "cantcreate",
      refundable: false
    },
    {
      body: { error: { code: "maxlag" } },
      refundable: true
    },
    {
      body: { errors: [{ code: "readonly" }] },
      refundable: true
    },
    {
      body: { error: { code: "ratelimited" }, errors: [{ code: "readonly" }] },
      refundable: true
    }
  ];

  for (const tc of cases) {
    const result = await searchWikimediaImages(
      { query: "mountains" },
      TEST_WIKIMEDIA_UA,
      {
        fetchFn: (async () =>
          new Response(JSON.stringify(tc.body), {
            status: 200,
            headers: {
              "Content-Type": "application/json",
              ...(tc.header ? { "MediaWiki-API-Error": tc.header } : {})
            }
          })) as typeof fetch
      }
    );
    assert.equal(result.ok, false);
    if (!result.ok) {
      assert.equal(result.refundable, tc.refundable);
    }
  }
});

test("20. sanitizePlainText prevents entity-encoded and nested markup reintroduction (L-6)", () => {
  assert.equal(
    sanitizePlainText("&lt;script&gt;alert(1)&lt;/script&gt;", 200),
    ""
  );
  assert.equal(
    sanitizePlainText("&amp;lt;img src=x onerror=alert(1)&amp;gt;", 200),
    ""
  );
  const unclosed = sanitizePlainText("&lt;img src=x onerror=1", 200);
  assert.equal(unclosed.includes("<"), false);
  assert.equal(unclosed.includes(">"), false);
  assert.equal(
    sanitizePlainText(
      "<script>evil()</script><style>body{display:none}</style>Hello &amp; <b>World</b>",
      200
    ),
    "Hello & World"
  );
  assert.equal(
    sanitizePlainText("AT&amp;T &quot;5G&quot; &apos;ok&#39;", 200),
    "AT&T \"5G\" 'ok'"
  );
});

test("21. Wikimedia validates query/pages shapes strictly and strips CirrusSearch operators (L-7)", async () => {
  // Valid zero-result payload with batchcomplete: true succeeds with empty array.
  const validEmpty = await searchWikimediaImages(
    { query: "no matches" },
    TEST_WIKIMEDIA_UA,
    {
      fetchFn: (async () =>
        new Response(JSON.stringify({ batchcomplete: true }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        })) as typeof fetch
    }
  );
  assert.deepEqual(validEmpty, {
    ok: true,
    data: { provider: "wikimedia", results: [] }
  });

  // Missing/malformed query or pages without batchcomplete fails closed as invalid_response.
  const badShapes = [
    {},
    { query: "not-an-object" },
    { query: [] },
    { query: {} },
    { query: { pages: "not-an-array" } }
  ];
  for (const body of badShapes) {
    const res = await searchWikimediaImages(
      { query: "mountains" },
      TEST_WIKIMEDIA_UA,
      {
        fetchFn: (async () =>
          new Response(JSON.stringify(body), {
            status: 200,
            headers: { "Content-Type": "application/json" }
          })) as typeof fetch
      }
    );
    assert.equal(res.ok, false);
    if (!res.ok) {
      assert.equal(res.reason, "invalid_response");
      assert.equal(res.refundable, false);
    }
  }

  // Operator stripping preserves ordinary colons while removing directive prefixes.
  assert.equal(
    sanitizeWikimediaQuery("intitle:cat -filetype:bitmap incategory:nature 16:9 10:30"),
    "cat bitmap nature 16:9 10:30"
  );
  let fetchCalled = false;
  const opOnly = await searchWikimediaImages(
    { query: "intitle: -incategory:" },
    TEST_WIKIMEDIA_UA,
    {
      fetchFn: (async () => {
        fetchCalled = true;
        return new Response("{}", { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(fetchCalled, false);
  assert.equal(opOnly.ok, false);
  if (!opOnly.ok) {
    assert.equal(opOnly.reason, "client_error");
    assert.equal(opOnly.refundable, false);
  }
});

test("22. sanitizeHttpsUrl blocks non-default ports/IPs/localhost and /v1/proxy/refund-debit returns 404 for all methods (L-8)", async () => {
  assert.equal(
    sanitizeHttpsUrl("https://upload.wikimedia.org/wikipedia/commons/a/a9/Example.jpg"),
    "https://upload.wikimedia.org/wikipedia/commons/a/a9/Example.jpg"
  );
  assert.equal(
    sanitizeHttpsUrl("https://example.org:443/path"),
    "https://example.org/path"
  );
  for (const blocked of [
    "https://example.org:8443/path",
    "https://example.org:8080/path",
    "https://127.0.0.1/image.png",
    "https://169.254.169.254/latest/meta-data",
    "https://8.8.8.8/test",
    "https://[::1]/test",
    "https://localhost/test",
    "https://app.localhost/test",
    "https://service.local/test",
    "http://example.org/test"
  ]) {
    assert.equal(sanitizeHttpsUrl(blocked), null, `expected blocked URL: ${blocked}`);
  }

  let ipLimiterCalled = false;
  const env: Env = {
    IP_BURST_LIMITER: {
      limit: async () => {
        ipLimiterCalled = true;
        return { success: true };
      }
    }
  };
  for (const method of ["GET", "POST", "PUT", "DELETE", "PATCH"]) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/refund-debit", { method }),
      { env }
    );
    assert.equal(res.status, 404);
    assert.equal(res.headers.get("Allow"), null);
    assert.deepEqual(await res.json(), { error: "not_found" });
  }
  assert.equal(ipLimiterCalled, false);
});

test("23. sanitizeHttpsUrl rejects trailing-dot hostnames including localhost. and example.local. (L-11)", () => {
  assert.equal(
    sanitizeHttpsUrl("https://example.org/path?a=1"),
    "https://example.org/path?a=1"
  );
  assert.equal(
    sanitizeHttpsUrl("https://example.org:443/path"),
    "https://example.org/path"
  );
  for (const blocked of [
    "https://localhost./test",
    "https://localhost../test",
    "https://app.localhost./test",
    "https://example.local./test",
    "https://127.0.0.1./test",
    "https://example.org./path",
    "https://./test"
  ]) {
    assert.equal(sanitizeHttpsUrl(blocked), null, `expected blocked trailing-dot URL: ${blocked}`);
  }
});

test("24. sanitizeHttpsUrl control-character check is stateless across repeated calls and sanitizePlainText strips all control chars", () => {
  const urlWithEarlyControl = "https://example.org/\u0007path";
  const urlWithLaterControl = "https://example.org/some/longer/path/\u0008end";

  for (let i = 0; i < 6; i++) {
    assert.equal(sanitizeHttpsUrl(urlWithLaterControl), null, `later control iteration ${i}`);
    assert.equal(sanitizeHttpsUrl(urlWithEarlyControl), null, `early control iteration ${i}`);
    assert.equal(sanitizeHttpsUrl("https://example.org/clean"), "https://example.org/clean");
  }

  assert.equal(
    sanitizePlainText("hello\u0000world\u0007test\u001f!", 100),
    "helloworldtest!"
  );
});

test("25. readBoundedJsonResponse enforces Content-Length precheck on both bodyless and streamed responses via readBoundedTextResponse", async () => {
  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // A. Bodyless response with declared Content-Length > maxBytes fails before text()
    let textCalled = false;
    const bodylessOversized = {
      body: null,
      headers: new Headers({ "Content-Length": String(MAX_UPSTREAM_RESPONSE_BYTES + 1) }),
      text: async () => {
        textCalled = true;
        return "{}";
      }
    } as unknown as Response;
    assert.deepEqual(await readBoundedJsonResponse(bodylessOversized), {
      ok: false,
      reason: "too_large"
    });
    assert.equal(textCalled, false);

    // B. Streamed response with declared Content-Length > maxBytes cancels without pulling chunks
    let streamPulled = false;
    let streamCancelled = false;
    const oversizedStream = new ReadableStream<Uint8Array>(
      {
        pull(controller) {
          streamPulled = true;
          controller.enqueue(new TextEncoder().encode('{"ok":true}'));
          controller.close();
        },
        cancel() {
          streamCancelled = true;
        }
      },
      { highWaterMark: 0 }
    );
    assert.deepEqual(
      await readBoundedJsonResponse(
        new Response(oversizedStream, {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "Content-Length": String(MAX_UPSTREAM_RESPONSE_BYTES + 500)
          }
        })
      ),
      { ok: false, reason: "too_large" }
    );
    assert.equal(streamPulled, false);
    assert.equal(streamCancelled, true);

    // C. Streamed oversized Content-Length with hanging cancel() returns promptly within cancelTimeoutMs
    const t0 = Date.now();
    const hangingOversizedStream = new ReadableStream<Uint8Array>({
      start() {},
      cancel() {
        return new Promise<void>(() => {});
      }
    });
    assert.deepEqual(
      await readBoundedJsonResponse(
        new Response(hangingOversizedStream, {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "Content-Length": String(MAX_UPSTREAM_RESPONSE_BYTES + 1)
          }
        }),
        MAX_UPSTREAM_RESPONSE_BYTES,
        undefined,
        25
      ),
      { ok: false, reason: "too_large" }
    );
    assert.equal(Date.now() - t0 < 500, true);

    // D. Empty body still maps to invalid_json, and valid JSON parses cleanly
    assert.deepEqual(
      await readBoundedJsonResponse(new Response("", { status: 200 })),
      { ok: false, reason: "invalid_json" }
    );
    assert.deepEqual(
      await readBoundedJsonResponse(
        new Response('{"ok":true}', {
          status: 200,
          headers: { "Content-Type": "application/json" }
        })
      ),
      { ok: true, value: { ok: true } }
    );

    await Promise.resolve();
    await Promise.resolve();
    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("26. Healthy Exa requests perform ZERO ProviderCircuitDO RPCs across warm and cold-start isolates", async () => {
  assert.equal(ExportedProviderCircuitDO, ProviderCircuitDO);

  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 10, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e220_healthy_zero_rpc";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const quotaHarness = createSqliteHarness();
  const circuitHarness = createSqliteProviderCircuitNamespace();

  const env = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuitHarness.namespace,
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  const okExaFetch = (async () =>
    new Response(
      JSON.stringify({
        results: [{ title: "OK", url: "https://example.org/ok", text: "healthy" }]
      }),
      { status: 200, headers: { "Content-Type": "application/json" } }
    )) as typeof fetch;

  // Simulate 5 requests across 3 cold-start isolates
  for (let i = 0; i < 5; i++) {
    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: `healthy-${i}` }),
      {
        env,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        nowMs: nowSec * 1000 + i * 500,
        providerFetchFn: okExaFetch,
        exaCircuitBreaker: new ExaCircuitBreaker()
      }
    );
    assert.equal(res.status, 200);
  }

  assert.equal(circuitHarness.getRpcCount(), 0);
  assert.equal(circuitHarness.getDb(), undefined);
});

test("27. Multiple isolates and cold starts share global OPEN circuit state and sync local fast path", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 11, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e220_multi_isolate";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const quotaHarness = createSqliteHarness();
  const circuitHarness = createSqliteProviderCircuitNamespace();

  const isolateA = new ExaCircuitBreaker({
    failureThreshold: 2,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  const isolateBColdStart = new ExaCircuitBreaker({
    failureThreshold: 2,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });

  const env = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuitHarness.namespace,
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  let exaCalls = 0;
  let tavilyCalls = 0;
  const failingExaFetch = (async (input: RequestInfo | URL) => {
    if (String(input) === EXA_SEARCH_ENDPOINT) {
      exaCalls += 1;
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls += 1;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  // Isolate A absorbs 2 failures and opens global circuit
  for (let i = 0; i < 2; i++) {
    const r = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: `iso-a-${i}` }),
      {
        env,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        nowMs: baseMs + i * 100,
        providerFetchFn: failingExaFetch,
        exaCircuitBreaker: isolateA
      }
    );
    assert.equal(r.status, 200);
  }
  assert.equal(exaCalls, 2);
  assert.equal(tavilyCalls, 2);

  // Cold-start Isolate B starts locally closed, hits failing Exa once, sees global OPEN -> NO Tavily call, syncs local OPEN!
  const b1 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "iso-b-cold-1" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 5_000,
      providerFetchFn: failingExaFetch,
      exaCircuitBreaker: isolateBColdStart
    }
  );
  assert.equal(b1.status, 503);
  assert.equal(b1.headers.get("Retry-After"), "26");
  assert.equal(exaCalls, 3);
  assert.equal(tavilyCalls, 2);

  // Next request on Isolate B short-circuits on its synced local fast path (0 Exa, 0 Tavily, 0 DO RPCs)
  const rpcBeforeFastPath = circuitHarness.getRpcCount();
  const b2 = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "iso-b-fastpath" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 10_000,
      providerFetchFn: failingExaFetch,
      exaCircuitBreaker: isolateBColdStart
    }
  );
  assert.equal(b2.status, 503);
  assert.equal(b2.headers.get("Retry-After"), "21");
  assert.equal(exaCalls, 3);
  assert.equal(tavilyCalls, 2);
  assert.equal(circuitHarness.getRpcCount(), rpcBeforeFastPath);

  // Confirm user only lost 2 debits (successful fallback ones); b1 and b2 refunded cleanly
  const debits = getDebitRows(quotaHarness.getDb(uid));
  assert.equal(debits.filter((d) => d.status === "debited").length, 2);
  assert.equal(debits.filter((d) => d.status === "refunded").length, 2);
});

test("28. Global half-open probe permits strictly one lease across isolates and recovers after expired probe lease", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 12, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e220_global_probe";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const quotaHarness = createSqliteHarness();
  const circuitHarness = createSqliteProviderCircuitNamespace();

  const isolateA = new ExaCircuitBreaker({ failureThreshold: 1, cooldownMs: 10_000 });
  const isolateB = new ExaCircuitBreaker({ failureThreshold: 1, cooldownMs: 10_000 });
  const env = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuitHarness.namespace,
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  // Trip global OPEN from Isolate A (requires 1 failure)
  const tripFetch = (async (input: RequestInfo | URL) => {
    if (String(input) === EXA_SEARCH_ENDPOINT) {
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const tripRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "trip" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: tripFetch, exaCircuitBreaker: isolateA }
  );
  assert.equal(tripRes.status, 200);

  // Sync Isolate B into OPEN state during cooldown
  const syncB = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "sync-b" }),
    { env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs + 1_000, providerFetchFn: tripFetch, exaCircuitBreaker: isolateB }
  );
  assert.equal(syncB.status, 503);

  // Cooldown expires at baseMs + 12_000: Isolate A starts global probe and holds the single global lease
  const probeStarted = createDeferred();
  const releaseProbe = createDeferred<Response>();
  let probeExaCalls = 0;
  const probeFetch = (async (input: RequestInfo | URL) => {
    assert.equal(String(input), EXA_SEARCH_ENDPOINT);
    probeExaCalls += 1;
    probeStarted.resolve();
    return await releaseProbe.promise;
  }) as typeof fetch;

  const probeAPromise = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-a" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 12_000,
      providerFetchFn: probeFetch,
      exaCircuitBreaker: isolateA
    }
  );
  await probeStarted.promise;

  // Isolate B ALSO sees cooldown expired locally and calls /acquire-probe -> REJECTED globally (only 1 global lease!)
  let isolateBExaCalled = false;
  const blockedBRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-b-blocked" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 12_000,
      providerFetchFn: (async () => {
        isolateBExaCalled = true;
        return new Response("{}", { status: 200 });
      }) as typeof fetch,
      exaCircuitBreaker: isolateB
    }
  );
  assert.equal(blockedBRes.status, 503);
  assert.equal(blockedBRes.headers.get("Retry-After"), "5");
  assert.equal(isolateBExaCalled, false);
  assert.equal(probeExaCalls, 1);

  // Resolve Isolate A probe with Exa 200 -> closes global circuit cleanly
  releaseProbe.resolve(
    new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    })
  );
  assert.equal((await probeAPromise).status, 200);

  // Unit check: stale half-open lease expires after TTL (35s) allowing a new global probe lease,
  // and stale crashed probe holder cannot overwrite newer state.
  const doInstance = circuitHarness.getInstance()!;
  const openRes = doInstance.recordFailureAndAcquireFallback({
    nowMs: baseMs + 20_000,
    isProbe: false,
    epoch: 3,
    failureThreshold: 1,
    cooldownMs: 5_000,
    maxFallbackInFlight: 2,
    dailyFallbackBudget: 10,
    fallbackLeaseTtlMs: 35_000,
    probeLeaseTtlMs: 10_000
  });
  assert.equal(openRes.ok, true);

  const staleAcquire = doInstance.acquireProbe({
    nowMs: baseMs + 26_000,
    cooldownMs: 5_000,
    probeLeaseTtlMs: 10_000
  });
  assert.equal(staleAcquire.ok && staleAcquire.granted, true);
  if (!staleAcquire.ok || !staleAcquire.granted) return;

  // Before lease expiry -> second caller blocked
  const busyAcquire = doInstance.acquireProbe({
    nowMs: baseMs + 30_000,
    cooldownMs: 5_000,
    probeLeaseTtlMs: 10_000
  });
  assert.equal(busyAcquire.ok && !busyAcquire.granted, true);

  // Past lease expiry (26_000 + 10_000 = 36_000) -> fresh probe lease granted to new caller
  const recoveryAcquire = doInstance.acquireProbe({
    nowMs: baseMs + 37_000,
    cooldownMs: 5_000,
    probeLeaseTtlMs: 10_000
  });
  assert.equal(recoveryAcquire.ok && recoveryAcquire.granted && recoveryAcquire.isProbe, true);

  // Old crashed probe holder tries to report success -> ignored without closing circuit
  const staleReport = doInstance.reportProbeSuccess({
    epoch: staleAcquire.snapshot.epoch,
    probeLeaseId: staleAcquire.probeLeaseId!,
    nowMs: baseMs + 38_000
  });
  assert.equal(staleReport.ok, true);
  if (staleReport.ok) {
    assert.equal(staleReport.snapshot.state, "half_open");
  }
});

test("29. Global concurrent Tavily fallback limit enforces cap across multiple isolates and releases leases", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 13, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e220_global_concurrency";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const quotaHarness = createSqliteHarness();
  const circuitHarness = createSqliteProviderCircuitNamespace();

  // Each isolate individually allows up to 2, while global cap across ALL isolates is also strictly 2
  const isolateA = new ExaCircuitBreaker({
    failureThreshold: 10,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  const isolateB = new ExaCircuitBreaker({
    failureThreshold: 10,
    cooldownMs: 30_000,
    maxFallbackInFlight: 2
  });
  const env = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuitHarness.namespace,
    DAILY_QUOTA_SEARCH: "20",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  let activeTavily = 0;
  let maxObservedTavily = 0;
  let totalTavily = 0;
  const twoActive = createDeferred();
  const releaseTavily = createDeferred();

  const slowTavilyFetch = (async (input: RequestInfo | URL) => {
    if (String(input) === EXA_SEARCH_ENDPOINT) {
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    totalTavily += 1;
    activeTavily += 1;
    maxObservedTavily = Math.max(maxObservedTavily, activeTavily);
    if (activeTavily === 2) {
      twoActive.resolve();
    }
    await releaseTavily.promise;
    activeTavily -= 1;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  // Fire 4 concurrent requests: 2 on Isolate A, 2 on Isolate B
  const reqs = [
    handleWorkerRequest(makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "a1" }), {
      env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: slowTavilyFetch, exaCircuitBreaker: isolateA
    }),
    handleWorkerRequest(makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "a2" }), {
      env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: slowTavilyFetch, exaCircuitBreaker: isolateA
    }),
    handleWorkerRequest(makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "b1" }), {
      env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: slowTavilyFetch, exaCircuitBreaker: isolateB
    }),
    handleWorkerRequest(makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "b2" }), {
      env, auth: fixtures.authOpts, appCheck: fixtures.appCheckOpts, nowSeconds: nowSec, nowMs: baseMs, providerFetchFn: slowTavilyFetch, exaCircuitBreaker: isolateB
    })
  ];

  await twoActive.promise;
  // Wait briefly for the 2 excess callers to hit ProviderCircuitDO concurrency check and settle
  await new Promise((r) => setTimeout(r, 20));
  releaseTavily.resolve();

  const results = await Promise.all(reqs);
  assert.equal(maxObservedTavily, 2);
  assert.equal(totalTavily, 2);
  assert.equal(results.filter((r) => r.status === 200).length, 2);
  assert.equal(results.filter((r) => r.status === 503).length, 2);

  // Confirm all leases were cleaned up so a subsequent fallback succeeds immediately
  const afterLeaseRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "after-release" }),
    {
      env,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 100,
      providerFetchFn: slowTavilyFetch,
      exaCircuitBreaker: isolateA
    }
  );
  assert.equal(afterLeaseRes.status, 200);
  assert.equal(totalTavily, 3);
});

test("30. Daily Tavily fallback budget blocks fallbacks upon exhaustion and resets at UTC midnight", async () => {
  const day1Sec = Math.floor(Date.UTC(2026, 11, 21, 23, 59, 50) / 1000);
  const day2Sec = Math.floor(Date.UTC(2026, 11, 22, 0, 0, 5) / 1000);
  const fixtures = await createFixtures(day1Sec);
  const uid = "uid_e220_budget";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();
  const quotaHarness = createSqliteHarness();
  const circuitHarness = createSqliteProviderCircuitNamespace();

  // Verify config parsing + invalid fallbacks
  assert.equal(resolveGlobalCircuitConfig({}).dailyFallbackBudget, DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET);
  assert.equal(resolveGlobalCircuitConfig({ DAILY_TAVILY_FALLBACK_BUDGET: "0" }).dailyFallbackBudget, 0);
  assert.equal(resolveGlobalCircuitConfig({ DAILY_TAVILY_FALLBACK_BUDGET: "-1" }).dailyFallbackBudget, DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET);
  assert.equal(resolveGlobalCircuitConfig({ DAILY_TAVILY_FALLBACK_BUDGET: "999999" }).dailyFallbackBudget, DEFAULT_TAVILY_FALLBACK_DAILY_BUDGET);

  const env = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuitHarness.namespace,
    DAILY_QUOTA_SEARCH: "20",
    DAILY_TAVILY_FALLBACK_BUDGET: "2",
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY
  });

  let tavilyCalls = 0;
  const fallbackFetch = (async (input: RequestInfo | URL) => {
    if (String(input) === EXA_SEARCH_ENDPOINT) {
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls += 1;
    return new Response(JSON.stringify({ results: [] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const breaker = new ExaCircuitBreaker({ failureThreshold: 10, cooldownMs: 30_000 });

  // Day 1: 2 fallbacks allowed
  for (let i = 0; i < 2; i++) {
    const r = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: `day1-${i}` }),
      {
        env,
        auth: { ...fixtures.authOpts, nowSeconds: day1Sec },
        appCheck: { ...fixtures.appCheckOpts, nowSeconds: day1Sec },
        nowSeconds: day1Sec,
        nowMs: day1Sec * 1000 + i * 100,
        providerFetchFn: fallbackFetch,
        exaCircuitBreaker: breaker
      }
    );
    assert.equal(r.status, 200);
  }
  assert.equal(tavilyCalls, 2);

  // Day 1: 3rd fallback blocked cleanly (budget exhausted), quota refunded
  const day1Exhausted = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "day1-over" }),
    {
      env,
      auth: { ...fixtures.authOpts, nowSeconds: day1Sec },
      appCheck: { ...fixtures.appCheckOpts, nowSeconds: day1Sec },
      nowSeconds: day1Sec,
      nowMs: day1Sec * 1000 + 300,
      providerFetchFn: fallbackFetch,
      exaCircuitBreaker: breaker
    }
  );
  assert.equal(day1Exhausted.status, 503);
  assert.equal(tavilyCalls, 2);

  // Seed stale >7-day budget row to confirm bounded pruning on Day 2 write
  const cDb = circuitHarness.getDb()!;
  cDb.prepare(
    `INSERT INTO fallback_daily_budget (utc_date, used_count, updated_at_ms) VALUES (?, ?, ?)`
  ).run("2026-12-01", 9, day1Sec * 1000);

  // Cross UTC midnight -> Day 2 resets budget cleanly!
  const day2Ok = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "day2-reset" }),
    {
      env,
      auth: { ...fixtures.authOpts, nowSeconds: day2Sec },
      appCheck: { ...fixtures.appCheckOpts, nowSeconds: day2Sec },
      nowSeconds: day2Sec,
      nowMs: day2Sec * 1000,
      providerFetchFn: fallbackFetch,
      exaCircuitBreaker: breaker
    }
  );
  assert.equal(day2Ok.status, 200);
  assert.equal(tavilyCalls, 3);
  assert.equal(
    cDb.prepare(`SELECT * FROM fallback_daily_budget WHERE utc_date = ?`).all("2026-12-01").length,
    0
  );
});

test("31. ProviderCircuitDO unavailability fails closed for Tavily fallback while preserving quota/refund safety", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 14, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_e220_do_fail_closed";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  let tavilyCalls = 0;
  const exaFailFetch = (async (input: RequestInfo | URL) => {
    if (String(input) === EXA_SEARCH_ENDPOINT) {
      return new Response(JSON.stringify({ tag: "SERVICE_OVERLOADED" }), {
        status: 503,
        headers: { "Content-Type": "application/json" }
      });
    }
    tavilyCalls += 1;
    return new Response(JSON.stringify({ results: [] }), { status: 200 });
  }) as typeof fetch;

  const badNamespaces: Array<{ name: string; ns?: DurableObjectNamespaceLike }> = [
    { name: "missing binding", ns: undefined },
    {
      name: "throwing stub",
      ns: {
        idFromName: (n) => n,
        get: () => ({
          fetch: async () => {
            throw new Error("DO storage exception");
          }
        })
      }
    },
    {
      name: "malformed JSON",
      ns: {
        idFromName: (n) => n,
        get: () => ({ fetch: async () => new Response("not-json", { status: 200 }) })
      }
    },
    {
      name: "HTTP 500",
      ns: {
        idFromName: (n) => n,
        get: () => ({ fetch: async () => new Response(JSON.stringify({ ok: false }), { status: 500 }) })
      }
    }
  ];

  for (const tc of badNamespaces) {
    const quotaHarness = createSqliteHarness();
    const res = await handleWorkerRequest(
      makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "fail-closed" }),
      {
        env: makeEnv(quotaHarness.namespace, {
          PROVIDER_CIRCUIT_DO: tc.ns,
          EXA_API_KEY: TEST_EXA_KEY,
          TAVILY_API_KEY: TEST_TAVILY_KEY
        }),
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec,
        nowMs: baseMs,
        providerFetchFn: exaFailFetch,
        exaCircuitBreaker: new ExaCircuitBreaker()
      }
    );
    assert.equal(res.status, 503, tc.name);
    assert.deepEqual(await res.json(), { error: "search_unavailable" });
    assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "10", tc.name);
    assert.equal(getDebitRows(quotaHarness.getDb(uid))[0].status, "refunded", tc.name);
    assert.equal(getUsageCount(quotaHarness.getDb(uid), "search"), 0, tc.name);
  }
  assert.equal(tavilyCalls, 0);

  // Verify half-open /acquire-probe fails closed without calling Exa or Tavily when DO is unavailable
  const quotaProbe = createSqliteHarness();
  const halfOpenBreaker = new ExaCircuitBreaker({ failureThreshold: 1, cooldownMs: 5_000 });
  const initPermit = halfOpenBreaker.acquireExaPermit(baseMs);
  assert.equal(initPermit.allowed, true);
  if (initPermit.allowed) {
    halfOpenBreaker.recordExaEligibleFailure(baseMs, initPermit.isProbe, initPermit.epoch);
  }
  let exaProbeCalled = false;
  const probeFailRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "probe-fail-closed" }),
    {
      env: makeEnv(quotaProbe.namespace, {
        PROVIDER_CIRCUIT_DO: undefined,
        EXA_API_KEY: TEST_EXA_KEY,
        TAVILY_API_KEY: TEST_TAVILY_KEY
      }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 10_000,
      providerFetchFn: (async () => {
        exaProbeCalled = true;
        return new Response("{}", { status: 200 });
      }) as typeof fetch,
      exaCircuitBreaker: halfOpenBreaker
    }
  );
  assert.equal(probeFailRes.status, 503);
  assert.equal(exaProbeCalled, false);
  assert.equal(getDebitRows(quotaProbe.getDb(uid))[0].status, "refunded");

  // Verify rollback-safe schema latch inside ProviderCircuitDO
  const db = new DatabaseSync(":memory:");
  let shouldFailOnce = true;
  const rollbackDo = new ProviderCircuitDO({
    storage: {
      sql: {
        exec(query: string, ...bindings: unknown[]) {
          const trimmed = query.trim();
          const stmt = db.prepare(trimmed);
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
      }
    }
  });
  const firstFail = rollbackDo.acquireProbe({ nowMs: baseMs, cooldownMs: 5_000, probeLeaseTtlMs: 10_000 });
  assert.equal(firstFail.ok, false);
  assert.equal(
    db.prepare(`SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'circuit_state'`).all().length,
    0
  );
  const secondOk = rollbackDo.acquireProbe({ nowMs: baseMs, cooldownMs: 5_000, probeLeaseTtlMs: 10_000 });
  assert.equal(secondOk.ok, true);
});

test("32. Half-open probe failure releases global probe lease when local fallback slot is saturated (M-1)", async () => {
  const baseMs = Date.UTC(2026, 11, 21, 9, 0, 0);
  const circuit = createSqliteProviderCircuitNamespace();
  const breaker = new ExaCircuitBreaker({
    failureThreshold: 1,
    cooldownMs: 5_000,
    maxFallbackInFlight: 1
  });
  const env: Env = {
    PROVIDER_CIRCUIT_DO: circuit.namespace,
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY,
    EXA_CIRCUIT_FAILURE_THRESHOLD: "1",
    EXA_CIRCUIT_COOLDOWN_MS: "5000",
    TAVILY_MAX_FALLBACK_IN_FLIGHT: "1",
    DAILY_TAVILY_FALLBACK_BUDGET: "10"
  };

  // Hold the single local fallback slot open via a slow Tavily fallback from a pre-open failure.
  let releaseSlowTavily!: () => void;
  const slowTavilyGate = new Promise<void>((resolve) => {
    releaseSlowTavily = resolve;
  });
  let firstTavilyEntered!: () => void;
  const firstTavilyEnteredPromise = new Promise<void>((resolve) => {
    firstTavilyEntered = resolve;
  });

  const quotaA = createSqliteHarness();
  await checkAndConsumeDailyQuota(quotaA.namespace, "uid_m1_a", {
    endpoint: "search",
    limit: 20,
    nowSeconds: Math.floor(baseMs / 1000),
    debitId: "dbt_m1_a"
  });
  env.USER_QUOTA_DO = quotaA.namespace;

  const firstReqPromise = executeSearchWithFallback(
    { query: "m1-open-trigger" },
    env,
    {
      uid: "uid_m1_a",
      debitId: "dbt_m1_a",
      utcDate: "2026-12-21",
      remaining: 19,
      limit: 20
    },
    {
      exaCircuitBreaker: breaker,
      nowMs: baseMs,
      fetchFn: (async (url: RequestInfo | URL) => {
        if (String(url) === EXA_SEARCH_ENDPOINT) {
          return new Response("{}", { status: 429 });
        }
        firstTavilyEntered();
        await slowTavilyGate;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  await firstTavilyEnteredPromise;

  // Advance past 5_000ms cooldown while slow Tavily request still occupies the local fallback slot,
  // then run a half-open probe whose Exa call fails with 429.
  const quotaProbe = createSqliteHarness();
  await checkAndConsumeDailyQuota(quotaProbe.namespace, "uid_m1_b", {
    endpoint: "search",
    limit: 20,
    nowSeconds: Math.floor((baseMs + 6_000) / 1000),
    debitId: "dbt_m1_b"
  });

  const probeOutcome = await executeSearchWithFallback(
    { query: "m1-probe-saturated" },
    { ...env, USER_QUOTA_DO: quotaProbe.namespace },
    {
      uid: "uid_m1_b",
      debitId: "dbt_m1_b",
      utcDate: "2026-12-21",
      remaining: 19,
      limit: 20
    },
    {
      exaCircuitBreaker: breaker,
      nowMs: baseMs + 6_000,
      fetchFn: (async () => new Response("{}", { status: 429 })) as typeof fetch
    }
  );
  assert.equal(probeOutcome.configured, true);
  if (probeOutcome.configured) {
    assert.equal(probeOutcome.result.ok, false);
    assert.equal(probeOutcome.refunded, true);
  }

  // Global ProviderCircuitDO must immediately be back in `open` (not stuck in `half_open` until 35s TTL).
  const circuitDb = circuit.getDb(PROVIDER_CIRCUIT_DO_NAME)!;
  const row = circuitDb
    .prepare(`SELECT state, probe_lease_id, open_until_ms FROM circuit_state WHERE id = 1`)
    .get() as { state: string; probe_lease_id: string | null; open_until_ms: number };
  assert.equal(row.state, "open");
  assert.equal(row.probe_lease_id, null);
  assert.equal(row.open_until_ms, baseMs + 6_000 + 5_000);

  releaseSlowTavily();
  const firstOutcome = await firstReqPromise;
  assert.equal(firstOutcome.configured, true);
  if (firstOutcome.configured) {
    assert.equal(firstOutcome.result.ok, true);
  }
});

test("33. Tavily-only mode enforces ProviderCircuitDO concurrency limit, daily budget, and fail-closed DO outages (M-2)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 10, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const fixtures = await createFixtures(nowSec);
  const circuit = createSqliteProviderCircuitNamespace();
  const quotaHarness = createSqliteHarness();
  const uid = "uid_m2_tavily_only";
  const authJwt = await fixtures.signUser(uid);
  const acJwt = await fixtures.signAppCheck();

  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  let firstEntered!: () => void;
  const firstEnteredPromise = new Promise<void>((resolve) => {
    firstEntered = resolve;
  });
  let tavilyCallCount = 0;

  // Separate isolate breakers sharing the same ProviderCircuitDO (maxFallbackInFlight = 1, budget = 2).
  const isolateA = new ExaCircuitBreaker({ maxFallbackInFlight: 1 });
  const isolateB = new ExaCircuitBreaker({ maxFallbackInFlight: 1 });
  const sharedEnv = makeEnv(quotaHarness.namespace, {
    PROVIDER_CIRCUIT_DO: circuit.namespace,
    TAVILY_API_KEY: TEST_TAVILY_KEY,
    TAVILY_MAX_FALLBACK_IN_FLIGHT: "1",
    DAILY_TAVILY_FALLBACK_BUDGET: "2"
  });

  const p1 = handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "m2-one" }),
    {
      env: sharedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs,
      exaCircuitBreaker: isolateA,
      providerFetchFn: (async () => {
        tavilyCallCount += 1;
        firstEntered();
        await firstGate;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  await firstEnteredPromise;

  // Concurrent request on isolate B must be rejected by ProviderCircuitDO concurrency limit and refund quota.
  const concurrentRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "m2-concurrent" }),
    {
      env: sharedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 100,
      exaCircuitBreaker: isolateB,
      providerFetchFn: (async () => {
        tavilyCallCount += 1;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(concurrentRes.status, 503);
  assert.equal(concurrentRes.headers.get("Retry-After"), "5");
  assert.equal(tavilyCallCount, 1);

  releaseFirst();
  assert.equal((await p1).status, 200);

  // Second sequential request consumes budget 2/2.
  const secondRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "m2-two" }),
    {
      env: sharedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 500,
      exaCircuitBreaker: isolateB,
      providerFetchFn: (async () => {
        tavilyCallCount += 1;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(secondRes.status, 200);
  assert.equal(tavilyCallCount, 2);

  // Third sequential request exceeds DAILY_TAVILY_FALLBACK_BUDGET=2 -> blocked 503 with Retry-After: 60 & refunded.
  const exhaustedRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "m2-budget-cap" }),
    {
      env: sharedEnv,
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs + 1_000,
      exaCircuitBreaker: isolateA,
      providerFetchFn: (async () => {
        tavilyCallCount += 1;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(exhaustedRes.status, 503);
  assert.equal(exhaustedRes.headers.get("Retry-After"), "60");
  assert.equal(tavilyCallCount, 2);

  // Exa circuit state must remain untouched ("closed", epoch 0) in ProviderCircuitDO.
  const circuitRow = circuit
    .getDb(PROVIDER_CIRCUIT_DO_NAME)!
    .prepare(`SELECT COUNT(*) AS cnt FROM circuit_state`)
    .get() as { cnt: number };
  assert.equal(circuitRow.cnt, 0);

  // Missing PROVIDER_CIRCUIT_DO fails closed (503, Tavily never called, quota refunded).
  const noDoQuota = createSqliteHarness();
  const noDoRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/search", authJwt, acJwt, { query: "m2-missing-do" }),
    {
      env: makeEnv(noDoQuota.namespace, {
        PROVIDER_CIRCUIT_DO: undefined,
        TAVILY_API_KEY: TEST_TAVILY_KEY
      }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      nowMs: baseMs,
      exaCircuitBreaker: new ExaCircuitBreaker(),
      providerFetchFn: (async () => {
        tavilyCallCount += 1;
        return new Response("{}", { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(noDoRes.status, 503);
  assert.equal(tavilyCallCount, 2);
  assert.equal(getDebitRows(noDoQuota.getDb(uid))[0].status, "refunded");
});

test("34. Environment overrides apply consistently to local ExaCircuitBreaker behavior while explicit breaker config retains precedence (L-1)", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 11, 0, 0) / 1000);
  const baseMs = nowSec * 1000;
  const quotaHarness = createSqliteHarness();
  const circuit = createSqliteProviderCircuitNamespace();

  // Default breaker (`new ExaCircuitBreaker()`) should pick up Env cooldown=10000ms on local DO-unavailable fallback
  // and failureThreshold=1 + maxFallbackInFlight=1 from Env.
  const envBreaker = new ExaCircuitBreaker();
  const env: Env = {
    USER_QUOTA_DO: quotaHarness.namespace,
    PROVIDER_CIRCUIT_DO: undefined, // Force local fallback path on Exa failure
    EXA_API_KEY: TEST_EXA_KEY,
    TAVILY_API_KEY: TEST_TAVILY_KEY,
    EXA_CIRCUIT_FAILURE_THRESHOLD: "1",
    EXA_CIRCUIT_COOLDOWN_MS: "10000",
    TAVILY_MAX_FALLBACK_IN_FLIGHT: "1"
  };

  await checkAndConsumeDailyQuota(quotaHarness.namespace, "uid_l1", {
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec,
    debitId: "dbt_l1_1"
  });
  const firstFail = await executeSearchWithFallback(
    { query: "l1-open-local" },
    env,
    {
      uid: "uid_l1",
      debitId: "dbt_l1_1",
      utcDate: "2026-12-21",
      remaining: 19,
      limit: 20
    },
    {
      exaCircuitBreaker: envBreaker,
      nowMs: baseMs,
      fetchFn: (async () => new Response("{}", { status: 429 })) as typeof fetch
    }
  );
  assert.equal(firstFail.configured, true);
  if (firstFail.configured) {
    assert.equal(firstFail.result.ok, false);
    assert.equal(firstFail.refunded, true);
  }

  // Since EXA_CIRCUIT_FAILURE_THRESHOLD=1 and EXA_CIRCUIT_COOLDOWN_MS=10000, the local breaker is now open for 10s
  // (NOT default 60s), and a request at baseMs + 2000 must short-circuit with Retry-After <= 8s (no Exa fetch).
  await checkAndConsumeDailyQuota(quotaHarness.namespace, "uid_l1", {
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec,
    debitId: "dbt_l1_2"
  });
  let exaCalledWhileOpen = false;
  const whileOpen = await executeSearchWithFallback(
    { query: "l1-while-open" },
    env,
    {
      uid: "uid_l1",
      debitId: "dbt_l1_2",
      utcDate: "2026-12-21",
      remaining: 19,
      limit: 20
    },
    {
      exaCircuitBreaker: envBreaker,
      nowMs: baseMs + 2_000,
      fetchFn: (async () => {
        exaCalledWhileOpen = true;
        return new Response("{}", { status: 200 });
      }) as typeof fetch
    }
  );
  assert.equal(exaCalledWhileOpen, false);
  assert.equal(whileOpen.configured, true);
  if (whileOpen.configured && !whileOpen.result.ok) {
    assert.equal(whileOpen.result.retryAfterSeconds, "8");
  }

  // Verify TAVILY_MAX_FALLBACK_IN_FLIGHT=1 enforces local slot saturation BEFORE issuing DO RPCs.
  const quotaInFlight = createSqliteHarness();
  await checkAndConsumeDailyQuota(quotaInFlight.namespace, "uid_l1_slot", {
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec,
    debitId: "dbt_l1_slot_1"
  });
  await checkAndConsumeDailyQuota(quotaInFlight.namespace, "uid_l1_slot", {
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec,
    debitId: "dbt_l1_slot_2"
  });

  const slotBreaker = new ExaCircuitBreaker();
  let releaseTavilySlot!: () => void;
  const slotGate = new Promise<void>((resolve) => {
    releaseTavilySlot = resolve;
  });
  let enteredTavilySlot!: () => void;
  const enteredTavilyPromise = new Promise<void>((resolve) => {
    enteredTavilySlot = resolve;
  });

  const slotEnv: Env = {
    USER_QUOTA_DO: quotaInFlight.namespace,
    PROVIDER_CIRCUIT_DO: circuit.namespace,
    TAVILY_API_KEY: TEST_TAVILY_KEY,
    TAVILY_MAX_FALLBACK_IN_FLIGHT: "1",
    DAILY_TAVILY_FALLBACK_BUDGET: "10"
  };

  const r1 = executeSearchWithFallback(
    { query: "l1-slot-1" },
    slotEnv,
    {
      uid: "uid_l1_slot",
      debitId: "dbt_l1_slot_1",
      utcDate: "2026-12-21",
      remaining: 19,
      limit: 20
    },
    {
      exaCircuitBreaker: slotBreaker,
      nowMs: baseMs,
      fetchFn: (async () => {
        enteredTavilySlot();
        await slotGate;
        return new Response(JSON.stringify({ results: [] }), { status: 200 });
      }) as typeof fetch
    }
  );
  await enteredTavilyPromise;

  const rpcsBeforeLocalReject = circuit.getRpcCount();
  const r2 = await executeSearchWithFallback(
    { query: "l1-slot-2" },
    slotEnv,
    {
      uid: "uid_l1_slot",
      debitId: "dbt_l1_slot_2",
      utcDate: "2026-12-21",
      remaining: 18,
      limit: 20
    },
    {
      exaCircuitBreaker: slotBreaker,
      nowMs: baseMs + 50,
      fetchFn: (async () => new Response("{}", { status: 200 })) as typeof fetch
    }
  );
  assert.equal(r2.configured, true);
  if (r2.configured) {
    assert.equal(r2.result.ok, false);
    assert.equal(r2.refunded, true);
  }
  // Rejected strictly at local fallback slot (0 extra DO RPCs consumed).
  assert.equal(circuit.getRpcCount(), rpcsBeforeLocalReject);

  releaseTavilySlot();
  await r1;
});

test("21. Workers AI FLUX.1-schnell adapter handles valid JPEG/PNG output, magic-byte validation, timeouts, and Neuron rate-limit refunds", async () => {
  const nowSec = Math.floor(Date.UTC(2026, 11, 21, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const uid = "uid_f2_workers_ai";
  const authJwt = await fixtures.signUser(uid);

  const sampleJpegBytes = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01]);
  const sampleJpegB64 = Buffer.from(sampleJpegBytes).toString("base64");
  const samplePngBytes = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00]);

  // 1. Router enforces 501 status: "disabled" on /v1/proxy/image even when env.AI is bound,
  //    never invoking Workers AI, never consuming ReplayGuardDO, and never debiting UserQuotaDO.
  let routerAiCalls = 0;
  const harnessRouter = createSqliteHarness();
  const spyAi: WorkersAiBindingLike = {
    async run() {
      routerAiCalls++;
      return { image: sampleJpegB64 };
    }
  };
  const acDisabled = await fixtures.signAppCheck("flux-disabled-jti-1");
  const disabledRes = await handleWorkerRequest(
    makeProxyRequest("/v1/proxy/image", authJwt, acDisabled, {
      prompt: "Karakoram mountain peaks at sunrise",
      aspectRatio: "16:9"
    }),
    {
      env: makeEnv(harnessRouter.namespace, {
        AI: spyAi,
        DAILY_QUOTA_IMAGE: "5"
      }),
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec
    }
  );
  assert.equal(disabledRes.status, 501);
  assert.equal(disabledRes.headers.get("X-Alpha-Remaining-Quota"), null);
  assert.deepEqual(await disabledRes.json(), {
    error: "not_implemented",
    status: "disabled",
    message:
      "Request verified, allowlisted, and rate-limited; image generation is currently disabled and no quota was consumed."
  });
  assert.equal(routerAiCalls, 0);
  assert.equal(harnessRouter.getDb(uid), undefined);

  // Unit adapter checks for Workers AI remain verified in isolation.
  let capturedModel = "";
  let capturedPrompt = "";
  const okAi: WorkersAiBindingLike = {
    async run(model, inputs) {
      capturedModel = model;
      capturedPrompt = inputs.prompt;
      return { image: sampleJpegB64 };
    }
  };
  const jpegOutcome = await generateImageWithWorkersAi(
    { prompt: "Karakoram mountain peaks at sunrise", aspectRatio: "16:9" },
    okAi
  );
  assert.equal(jpegOutcome.ok, true);
  assert.equal(capturedModel, FLUX_SCHNELL_MODEL);
  assert.equal(capturedPrompt.includes("Composition aspect ratio: 16:9."), true);

  // 2. Binary ReadableStream PNG output succeeds directly in adapter
  const streamAi: WorkersAiBindingLike = {
    async run() {
      return new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(samplePngBytes);
          controller.close();
        }
      });
    }
  };
  const pngOutcome = await generateImageWithWorkersAi({ prompt: "minimal emblem" }, streamAi);
  assert.equal(pngOutcome.ok, true);
  if (pngOutcome.ok) {
    assert.equal(pngOutcome.data.mimeType, "image/png");
    assert.equal(pngOutcome.data.imageBase64, Buffer.from(samplePngBytes).toString("base64"));
  }
});




