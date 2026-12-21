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
import { handleWorkerRequest, type Env } from "../src/index.ts";
import {
  MAX_IMAGE_PROMPT_LENGTH,
  MAX_SEARCH_QUERY_LENGTH,
  generateServerDebitId,
  validateProxyPayload
} from "../src/proxy-contract.ts";
import {
  UserQuotaDO,
  checkAndConsumeDailyQuota,
  refundDailyQuota,
  type DurableObjectNamespaceLike,
  type DurableObjectStorageLike,
  type SqlStorageLike
} from "../src/user-quota-do.ts";

const subtle = webcrypto.subtle;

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
  let failRefundTx = false;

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
        if (failRefundTx) {
          throw new Error("Simulated SQLite storage exception");
        }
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
    getDb: (uid: string) => instances.get(uid)?.db,
    setFailRefundTx: (value: boolean) => {
      failRefundTx = value;
    }
  };
}

async function createFixtures(nowSec: number) {
  const authKey = await generateKeyPair("e1-auth-1");
  const acKey = await generateKeyPair("e1-ac-1");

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

function makeAllowAllEnv(namespace: DurableObjectNamespaceLike): Env {
  return {
    IP_BURST_LIMITER: { limit: async () => ({ success: true }) },
    UID_BURST_LIMITER: { limit: async () => ({ success: true }) },
    USER_QUOTA_DO: namespace,
    DAILY_QUOTA_SEARCH: "20",
    DAILY_QUOTA_IMAGE: "5"
  };
}

test("1. Server-generated debit IDs are opaque, unique, recorded in DO, and never echoed to client", async () => {
  const generated = new Set<string>();
  for (let i = 0; i < 50; i++) {
    const id = generateServerDebitId();
    assert.equal(/^dbt_[A-Za-z0-9_-]{32}$/.test(id), true);
    generated.add(id);
  }
  assert.equal(generated.size, 50);

  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const authJwt = await fixtures.signUser("uid_e1_debit");
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();

  const res = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        [APP_CHECK_HEADER_NAME]: acJwt,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.10"
      },
      body: JSON.stringify({ query: "alpha weather", maxResults: 5 })
    }),
    {
      env: {
        ...makeAllowAllEnv(harness.namespace),
        EXA_API_KEY: "exa_mock_foundation_key"
      },
      auth: fixtures.authOpts,
      appCheck: fixtures.appCheckOpts,
      nowSeconds: nowSec,
      providerFetchFn: (async () =>
        new Response(JSON.stringify({ results: [] }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        })) as typeof fetch
    }
  );

  assert.equal(res.status, 200);
  assert.equal(res.headers.get("X-Alpha-Remaining-Quota"), "19");
  const bodyText = await res.text();
  const db = harness.getDb("uid_e1_debit");
  assert.ok(db);

  const debits = db
    .prepare(`SELECT debit_id, endpoint, status FROM quota_debits`)
    .all() as Array<{ debit_id: string; endpoint: string; status: string }>;
  assert.equal(debits.length, 1);
  assert.equal(/^dbt_[A-Za-z0-9_-]{32}$/.test(debits[0].debit_id), true);
  assert.equal(debits[0].endpoint, "search");
  assert.equal(debits[0].status, "debited");
  assert.equal(bodyText.includes(debits[0].debit_id), false);
  assert.equal(bodyText.includes("uid_e1_debit"), false);
});

test("2. Client-supplied debitId, uid, ip, quota, endpoint, and __proto__ are rejected before quota debit", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const fixtures = await createFixtures(nowSec);
  const authJwt = await fixtures.signUser("uid_e1_reject");
  const acJwt = await fixtures.signAppCheck();
  const harness = createSqliteHarness();
  const env = makeAllowAllEnv(harness.namespace);

  const maliciousBodies = [
    '{"query":"hi","debitId":"dbt_client_spoofed"}',
    '{"query":"hi","debit_id":"dbt_client_spoofed"}',
    '{"query":"hi","uid":"other_uid"}',
    '{"query":"hi","ip":"203.0.113.1"}',
    '{"query":"hi","quota":9999}',
    '{"query":"hi","endpoint":"image"}',
    '{"query":"hi","__proto__":{"admin":true}}'
  ];

  for (const rawBody of maliciousBodies) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${authJwt}`,
          [APP_CHECK_HEADER_NAME]: acJwt,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.11"
        },
        body: rawBody
      }),
      {
        env,
        auth: fixtures.authOpts,
        appCheck: fixtures.appCheckOpts,
        nowSeconds: nowSec
      }
    );
    assert.equal(res.status, 400);
    assert.deepEqual(await res.json(), { error: "invalid_request" });
  }

  // Zero quota consumed because allowlist validation runs BEFORE UserQuotaDO debit
  assert.equal(harness.getDb("uid_e1_reject"), undefined);
});

test("3. Explicit allowlisted payload validator enforces valid and invalid search/image schemas", () => {
  // Valid payloads
  assert.deepEqual(validateProxyPayload("search", { query: "  test  " }), {
    ok: true,
    endpoint: "search",
    payload: { query: "test" }
  });
  assert.deepEqual(
    validateProxyPayload("search", { query: "news", maxResults: 10 }),
    {
      ok: true,
      endpoint: "search",
      payload: { query: "news", maxResults: 10 }
    }
  );
  assert.deepEqual(validateProxyPayload("image", { prompt: "sunset lake" }), {
    ok: true,
    endpoint: "image",
    payload: { prompt: "sunset lake" }
  });
  assert.deepEqual(
    validateProxyPayload("image", { prompt: "city", aspectRatio: "16:9" }),
    {
      ok: true,
      endpoint: "image",
      payload: { prompt: "city", aspectRatio: "16:9" }
    }
  );

  // Invalid search payloads
  const badSearch: Array<Record<string, unknown>> = [
    {},
    { query: "" },
    { query: "   " },
    { query: 123 },
    { query: "bad\u0000query" },
    { query: "a".repeat(MAX_SEARCH_QUERY_LENGTH + 1) },
    { query: "ok", maxResults: 0 },
    { query: "ok", maxResults: 11 },
    { query: "ok", maxResults: 2.5 },
    { query: "ok", maxResults: "5" },
    { query: "ok", prompt: "wrong-endpoint-field" }
  ];
  for (const body of badSearch) {
    assert.deepEqual(validateProxyPayload("search", body), {
      ok: false,
      status: 400,
      error: "invalid_request"
    });
  }

  // Invalid image payloads
  const badImage: Array<Record<string, unknown>> = [
    {},
    { prompt: "" },
    { prompt: "bad\u0007bell" },
    { prompt: "p".repeat(MAX_IMAGE_PROMPT_LENGTH + 1) },
    { prompt: "ok", aspectRatio: "21:9" },
    { prompt: "ok", aspectRatio: 1 },
    { prompt: "ok", query: "wrong-endpoint-field" }
  ];
  for (const body of badImage) {
    assert.deepEqual(validateProxyPayload("image", body), {
      ok: false,
      status: 400,
      error: "invalid_request"
    });
  }
});

test("4. Public Worker router keeps /refund-debit inaccessible (404)", async () => {
  const harness = createSqliteHarness();
  const res = await handleWorkerRequest(
    new Request("https://worker.local/refund-debit", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.12"
      },
      body: JSON.stringify({
        debitId: "dbt_test",
        endpoint: "search",
        utcDate: "2025-12-18"
      })
    }),
    { env: makeAllowAllEnv(harness.namespace) }
  );
  assert.equal(res.status, 404);
  assert.deepEqual(await res.json(), { error: "not_found" });
});

test("5. refundDailyQuota enforces idempotency, concurrency safety, UID/endpoint/date isolation, and fail-closed errors", async () => {
  const nowSec = Math.floor(Date.UTC(2025, 11, 18, 12, 0, 0) / 1000);
  const harness = createSqliteHarness();
  const debitId = generateServerDebitId();

  const consume = await checkAndConsumeDailyQuota(harness.namespace, "uid_owner", {
    endpoint: "search",
    limit: 20,
    nowSeconds: nowSec,
    debitId
  });
  assert.equal(consume.ok, true);
  if (!consume.ok) return;

  // Cross-UID refund rejected (404 in uid_other's isolated DO)
  const crossUid = await refundDailyQuota(harness.namespace, "uid_other", {
    debitId,
    endpoint: "search",
    utcDate: consume.utcDate
  });
  assert.deepEqual(crossUid, {
    ok: false,
    status: 404,
    error: "debit_not_found"
  });

  // Cross-endpoint refund rejected (403)
  const crossEndpoint = await refundDailyQuota(harness.namespace, "uid_owner", {
    debitId,
    endpoint: "image",
    utcDate: consume.utcDate
  });
  assert.deepEqual(crossEndpoint, { ok: false, status: 403, error: "forbidden" });

  // Cross-date refund rejected (403)
  const crossDate = await refundDailyQuota(harness.namespace, "uid_owner", {
    debitId,
    endpoint: "search",
    utcDate: "2025-12-17"
  });
  assert.deepEqual(crossDate, { ok: false, status: 403, error: "forbidden" });

  // Invalid calendar date / invalid debitId rejected (400)
  const invalidDate = await refundDailyQuota(harness.namespace, "uid_owner", {
    debitId,
    endpoint: "search",
    utcDate: "2025-02-30"
  });
  assert.deepEqual(invalidDate, {
    ok: false,
    status: 400,
    error: "invalid_request"
  });

  // Concurrent refund attempts (8 simultaneous calls): strictly 1 fresh refund, 7 idempotent no-ops
  const results = await Promise.all(
    Array.from({ length: 8 }, () =>
      refundDailyQuota(harness.namespace, "uid_owner", {
        debitId,
        endpoint: "search",
        utcDate: consume.utcDate
      })
    )
  );
  const freshCount = results.filter((r) => r.ok && !r.alreadyRefunded).length;
  const repeatCount = results.filter((r) => r.ok && r.alreadyRefunded).length;
  assert.equal(freshCount, 1);
  assert.equal(repeatCount, 7);

  // Confirm usage returned to exactly 0 (never negative)
  const db = harness.getDb("uid_owner");
  assert.ok(db);
  const row = db
    .prepare(
      `SELECT request_count FROM daily_usage WHERE utc_date = ? AND endpoint = ?`
    )
    .get(consume.utcDate, "search") as { request_count: number };
  assert.equal(row.request_count, 0);

  // Storage exception inside DO -> fail closed 503
  harness.setFailRefundTx(true);
  const storageErr = await refundDailyQuota(harness.namespace, "uid_owner", {
    debitId,
    endpoint: "search",
    utcDate: consume.utcDate
  });
  harness.setFailRefundTx(false);
  assert.deepEqual(storageErr, {
    ok: false,
    status: 503,
    error: "quota_unavailable"
  });

  // Missing namespace / malformed DO responses -> fail closed 503
  assert.deepEqual(
    await refundDailyQuota(undefined, "uid_owner", {
      debitId,
      endpoint: "search",
      utcDate: consume.utcDate
    }),
    { ok: false, status: 503, error: "quota_unavailable" }
  );

  const malformedRefundResponses = [
    () => new Response("not json", { status: 200 }),
    () =>
      new Response(JSON.stringify({ ok: true, alreadyRefunded: false }), {
        status: 500
      }),
    () =>
      new Response(JSON.stringify({ ok: true }), {
        status: 200
      }),
    () =>
      new Response(
        JSON.stringify({ ok: false, status: 403, error: "forbidden" }),
        { status: 200 }
      ),
    () =>
      new Response(
        JSON.stringify({ ok: false, status: 418, error: "teapot" }),
        { status: 418 }
      )
  ];

  for (const makeResp of malformedRefundResponses) {
    const badNs: DurableObjectNamespaceLike = {
      idFromName: (name) => name,
      get: () => ({ fetch: async () => makeResp() })
    };
    const outcome = await refundDailyQuota(badNs, "uid_owner", {
      debitId,
      endpoint: "search",
      utcDate: consume.utcDate
    });
    assert.deepEqual(outcome, {
      ok: false,
      status: 503,
      error: "quota_unavailable"
    });
  }
});

test("6. Legacy generic classifyUpstreamRefundDecision export has been removed (L-4)", async () => {
  const contractModule = (await import("../src/proxy-contract.ts")) as Record<string, unknown>;
  assert.equal("classifyUpstreamRefundDecision" in contractModule, false);
});
