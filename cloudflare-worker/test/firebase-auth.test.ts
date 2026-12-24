import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import {
  FIREBASE_EXPECTED_AUDIENCE,
  FIREBASE_EXPECTED_ISSUER,
  FIREBASE_JWKS_URL,
  createJwksCacheState,
  verifyFirebaseAuthRequest,
  type VerifyFirebaseAuthOptions
} from "../src/firebase-auth.ts";
import { handleWorkerRequest, type Env } from "../src/index.ts";

function createMockPhaseDEnv(): Env {
  return {
    IP_BURST_LIMITER: {
      limit: async () => ({ success: true })
    },
    UID_BURST_LIMITER: {
      limit: async () => ({ success: true })
    },
    USER_QUOTA_DO: {
      idFromName: (name: string) => name,
      get: () => ({
        fetch: async () =>
          new Response(
            JSON.stringify({
              ok: true,
              utcDate: "2025-12-18",
              endpoint: "search",
              remaining: 19,
              limit: 20
            }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          )
      })
    }
  };
}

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
  payload: Record<string, unknown>,
  headerOverrides: Record<string, unknown> = {}
): Promise<string> {
  const header = {
    alg: "RS256",
    typ: "JWT",
    kid: keyPair.kid,
    ...headerOverrides
  };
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

function buildValidPayload(nowSec: number, uid = "test-google-uid-123"): Record<string, unknown> {
  return {
    iss: FIREBASE_EXPECTED_ISSUER,
    aud: FIREBASE_EXPECTED_AUDIENCE,
    auth_time: nowSec - 60,
    user_id: uid,
    sub: uid,
    iat: nowSec - 30,
    exp: nowSec + 3600,
    email_verified: true,
    firebase: {
      sign_in_provider: "google.com"
    }
  };
}

function createMockJwksFetch(
  keysProvider: () => Array<Record<string, unknown>>,
  onFetch?: () => void
): typeof fetch {
  return (async (input: RequestInfo | URL): Promise<Response> => {
    const url = typeof input === "string" ? input : input.toString();
    assert.equal(url, FIREBASE_JWKS_URL);
    onFetch?.();
    return new Response(JSON.stringify({ keys: keysProvider() }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "public, max-age=3600"
      }
    });
  }) as typeof fetch;
}

test("1. Valid synthetic Firebase token with mocked JWKS succeeds and Worker returns temporary 501 without exposing UID", async () => {
  const key1 = await generateTestKeyPair("kid-valid-1");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_alpha_001"));

  const authOpts: VerifyFirebaseAuthOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createJwksCacheState(),
    fetchFn: createMockJwksFetch(() => [key1.publicJwk])
  };

  const req = new Request("https://worker.local/v1/proxy/search?uid=attacker_uid", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${jwt}`,
      "X-User-Id": "attacker_header_uid",
      "CF-Connecting-IP": "198.51.100.1",
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ uid: "attacker_body_uid", query: "test" })
  });

  const authRes = await verifyFirebaseAuthRequest(req, authOpts);
  assert.equal(authRes.ok, true);
  if (authRes.ok) {
    assert.equal(authRes.context.uid, "uid_alpha_001");
    assert.equal(authRes.context.signInProvider, "google.com");
    assert.equal(authRes.context.emailVerified, true);
  }

  const workerRes = await handleWorkerRequest(req, {
    env: createMockPhaseDEnv(),
    auth: {
      ...authOpts,
      jwksState: createJwksCacheState()
    }
  });
  // Phase C enforces X-Firebase-AppCheck immediately after Firebase Auth passes.
  assert.equal(workerRes.status, 403);
  const bodyText = await workerRes.text();
  assert.equal(bodyText.includes("app_check_required"), true);
  assert.equal(bodyText.includes("uid_alpha_001"), false);
  assert.equal(bodyText.includes(jwt), false);
  assert.equal(bodyText.includes("attacker"), false);
});

test("2. Expired token is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-exp-1");
  const nowSec = 1_766_000_000;
  const payload = {
    ...buildValidPayload(nowSec),
    iat: nowSec - 7200,
    auth_time: nowSec - 7200,
    exp: nowSec - 1
  };
  const jwt = await signJwt(key1, payload);

  const res = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: createMockJwksFetch(() => [key1.publicJwk])
    }
  );

  assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
});

test("3. Invalid signature and tampered payload are rejected with 401", async () => {
  const trustedKey = await generateTestKeyPair("kid-sig-1");
  const attackerKey = await generateTestKeyPair("kid-sig-1");
  const nowSec = 1_766_000_000;

  const wrongKeyJwt = await signJwt(attackerKey, buildValidPayload(nowSec));
  const validJwt = await signJwt(trustedKey, buildValidPayload(nowSec, "uid_legit"));
  const parts = validJwt.split(".");
  const tamperedPayload = toBase64Url(
    JSON.stringify(buildValidPayload(nowSec, "uid_forged"))
  );
  const tamperedJwt = `${parts[0]}.${tamperedPayload}.${parts[2]}`;

  for (const candidate of [wrongKeyJwt, tamperedJwt]) {
    const res = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${candidate}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockJwksFetch(() => [trustedKey.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
  }
});

test("4. Wrong audience is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-aud-1");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, {
    ...buildValidPayload(nowSec),
    aud: "other-firebase-project"
  });

  const res = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: createMockJwksFetch(() => [key1.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
});

test("5. Wrong issuer is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-iss-1");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, {
    ...buildValidPayload(nowSec),
    iss: "https://securetoken.google.com/other-firebase-project"
  });

  const res = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: createMockJwksFetch(() => [key1.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
});

test("6. Missing Authorization header is rejected with 401 on protected routes while GET /health stays public", async () => {
  const healthRes = await handleWorkerRequest(
    new Request("https://worker.local/health", { method: "GET" })
  );
  assert.equal(healthRes.status, 200);

  const proxyRes = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.1"
      },
      body: JSON.stringify({ query: "test" })
    }),
    { env: createMockPhaseDEnv() }
  );
  assert.equal(proxyRes.status, 401);
  assert.equal(
    proxyRes.headers.get("WWW-Authenticate"),
    'Bearer realm="alpha-ai"'
  );
});

test("7. Malformed Bearer headers are rejected with 401 and raw token is not echoed", async () => {
  const malformedHeaders = [
    "Basic dXNlcjpwYXNz",
    "Bearer",
    "Bearer part1.part2",
    "Bearer part1.part2.part3 extra",
    "Bearer invalid+base64/token=!!.b.c"
  ];

  for (const headerVal of malformedHeaders) {
    const res = await handleWorkerRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: {
          Authorization: headerVal,
          "Content-Type": "application/json",
          "CF-Connecting-IP": "198.51.100.1"
        },
        body: JSON.stringify({ query: "test" })
      }),
      { env: createMockPhaseDEnv() }
    );
    assert.equal(res.status, 401);
    const body = await res.text();
    assert.equal(body.includes(headerVal), false);
  }
});

test("8. Invalid algorithms (none, HS256) are rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-alg-1");
  const nowSec = 1_766_000_000;

  for (const alg of ["none", "HS256"]) {
    const jwt = await signJwt(key1, buildValidPayload(nowSec), { alg });
    const res = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
  }
});

test("9. Missing, empty, or >128-char UID (sub) is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-uid-1");
  const nowSec = 1_766_000_000;

  const base = buildValidPayload(nowSec);
  const { sub: _omitted, ...withoutSub } = base;
  const payloads = [
    withoutSub,
    { ...base, sub: "" },
    { ...base, sub: "   " },
    { ...base, sub: "u".repeat(129) }
  ];

  for (const p of payloads) {
    const jwt = await signJwt(key1, p);
    const res = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
  }
});

test("10. Unverified email is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-email-1");
  const nowSec = 1_766_000_000;

  for (const emailVerified of [false, "true", undefined]) {
    const payload = buildValidPayload(nowSec);
    if (emailVerified === undefined) {
      delete payload.email_verified;
    } else {
      payload.email_verified = emailVerified;
    }
    const jwt = await signJwt(key1, payload);
    const res = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
  }
});

test("11. Non-Google sign-in provider is rejected with 401", async () => {
  const key1 = await generateTestKeyPair("kid-prov-1");
  const nowSec = 1_766_000_000;

  for (const provider of ["anonymous", "password", undefined]) {
    const payload = buildValidPayload(nowSec);
    payload.firebase = provider ? { sign_in_provider: provider } : {};
    const jwt = await signJwt(key1, payload);
    const res = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 401, error: "unauthorized" });
  }
});

test("12. JWKS unavailable fails closed with 503", async () => {
  const key1 = await generateTestKeyPair("kid-down-1");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec));

  const failingFetch = (async (): Promise<Response> => {
    return new Response("upstream error", { status: 500 });
  }) as typeof fetch;

  const res = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${jwt}`,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.1"
      },
      body: JSON.stringify({ query: "test" })
    }),
    {
      env: createMockPhaseDEnv(),
      auth: {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: failingFetch
      }
    }
  );
  assert.equal(res.status, 503);
  assert.deepEqual(await res.json(), { error: "auth_service_unavailable" });
});

test("13. Legitimate key rotation succeeds while random unknown kid triggers bounded refresh only", async () => {
  const key1 = await generateTestKeyPair("kid-rot-1");
  const key2 = await generateTestKeyPair("kid-rot-2");
  let activeKeys = [key1.publicJwk];
  let fetchCount = 0;

  const state = createJwksCacheState();
  const mockFetch = createMockJwksFetch(
    () => activeKeys,
    () => {
      fetchCount += 1;
    }
  );

  const t0 = 1_766_000_000;
  const jwt1 = await signJwt(key1, buildValidPayload(t0, "uid_user_1"));
  const res1 = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt1}` }
    }),
    {
      nowSeconds: t0,
      nowMs: t0 * 1000,
      cacheStore: null,
      jwksState: state,
      fetchFn: mockFetch,
      unknownKidRefreshCooldownMs: 60_000
    }
  );
  assert.equal(res1.ok, true);
  assert.equal(fetchCount, 1);

  // Rotate to key2; t0 + 5s satisfies cooldown (lastForcedRefreshAttemptMs was -Infinity)
  activeKeys = [key1.publicJwk, key2.publicJwk];
  const jwt2 = await signJwt(key2, buildValidPayload(t0 + 5, "uid_user_2"));
  const res2 = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt2}` }
    }),
    {
      nowSeconds: t0 + 5,
      nowMs: (t0 + 5) * 1000,
      cacheStore: null,
      jwksState: state,
      fetchFn: mockFetch,
      unknownKidRefreshCooldownMs: 60_000
    }
  );
  assert.equal(res2.ok, true);
  assert.equal(fetchCount, 2);

  // Flood with 5 random unknown kids within cooldown -> ZERO extra JWKS network calls
  for (let i = 0; i < 5; i++) {
    const unknownKey = await generateTestKeyPair(`unknown-kid-${i}`);
    const badJwt = await signJwt(unknownKey, buildValidPayload(t0 + 10));
    const badRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${badJwt}` }
      }),
      {
        nowSeconds: t0 + 10 + i,
        nowMs: (t0 + 10 + i) * 1000,
        cacheStore: null,
        jwksState: state,
        fetchFn: mockFetch,
        unknownKidRefreshCooldownMs: 60_000
      }
    );
    assert.deepEqual(badRes, { ok: false, status: 401, error: "unauthorized" });
  }
  assert.equal(fetchCount, 2);
});

test("14. Account switching derives isolated verified UID from each token independently", async () => {
  const key1 = await generateTestKeyPair("kid-acct-1");
  const nowSec = 1_766_000_000;
  const state = createJwksCacheState();
  const mockFetch = createMockJwksFetch(() => [key1.publicJwk]);

  const jwtUserA = await signJwt(key1, buildValidPayload(nowSec, "uid_account_A"));
  const jwtUserB = await signJwt(key1, buildValidPayload(nowSec, "uid_account_B"));

  const authA = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwtUserA}` }
    }),
    { nowSeconds: nowSec, nowMs: nowSec * 1000, cacheStore: null, jwksState: state, fetchFn: mockFetch }
  );
  const authB = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwtUserB}` }
    }),
    { nowSeconds: nowSec, nowMs: nowSec * 1000, cacheStore: null, jwksState: state, fetchFn: mockFetch }
  );

  assert.equal(authA.ok, true);
  assert.equal(authB.ok, true);
  if (authA.ok && authB.ok) {
    assert.equal(authA.context.uid, "uid_account_A");
    assert.equal(authB.context.uid, "uid_account_B");
    assert.notEqual(authA.context.uid, authB.context.uid);
  }
});

test("15. Oversized Firebase Auth JWKS response (>64 KB) is cancelled and fails closed with 503 (L-9)", async () => {
  const key1 = await generateTestKeyPair("kid-oversize-auth");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_oversize_auth"));
  let cancelled = false;
  const oversizedFetch = (async () => {
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(70_000).fill(0x20));
      },
      cancel() {
        cancelled = true;
      }
    });
    return new Response(stream, {
      status: 200,
      headers: { "Content-Type": "application/json" }
    });
  }) as typeof fetch;

  const res = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: oversizedFetch
    }
  );
  assert.deepEqual(res, {
    ok: false,
    status: 503,
    error: "auth_service_unavailable"
  });
  assert.equal(cancelled, true);
});

test("16. Firebase Auth JWKS reader enforces Content-Length precheck, bounded cancel, abort timeout, and cached size cap (L-12)", async () => {
  const key1 = await generateTestKeyPair("kid-l12-auth");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_l12_auth"));

  // A. Bodyless response with Content-Length > 64 KB rejected before response.text()
  let textCalled = false;
  const bodylessRes = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: (async () =>
        ({
          ok: true,
          status: 200,
          body: null,
          headers: new Headers({ "Content-Length": "70000" }),
          text: async () => {
            textCalled = true;
            return "{}";
          }
        }) as unknown as Response) as typeof fetch
    }
  );
  assert.deepEqual(bodylessRes, {
    ok: false,
    status: 503,
    error: "auth_service_unavailable"
  });
  assert.equal(textCalled, false);

  // B. Oversized streamed JWKS with non-resolving cancel() returns 503 promptly
  const t0 = Date.now();
  const hangCancelRes = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      fetchFn: (async () =>
        new Response(
          new ReadableStream<Uint8Array>({
            start(controller) {
              controller.enqueue(new Uint8Array(70_000).fill(0x20));
            },
            cancel() {
              return new Promise<void>(() => {});
            }
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        )) as typeof fetch
    }
  );
  assert.deepEqual(hangCancelRes, {
    ok: false,
    status: 503,
    error: "auth_service_unavailable"
  });
  assert.equal(Date.now() - t0 < 1500, true);

  // C. Stalled JWKS body aborts at jwksTimeoutMs and fails closed with 503
  const stalledRes = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createJwksCacheState(),
      jwksTimeoutMs: 40,
      fetchFn: (async () =>
        new Response(
          new ReadableStream<Uint8Array>({
            start() {},
            cancel() {
              return new Promise<void>(() => {});
            }
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        )) as typeof fetch
    }
  );
  assert.deepEqual(stalledRes, {
    ok: false,
    status: 503,
    error: "auth_service_unavailable"
  });

  // D. Oversized cached JWKS response (>64 KB) is skipped and falls through to network fetch
  let networkCalls = 0;
  let cacheCancelled = false;
  const cachedOk = await verifyFirebaseAuthRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { Authorization: `Bearer ${jwt}` }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      jwksState: createJwksCacheState(),
      cacheStore: {
        match: async () =>
          new Response(
            new ReadableStream<Uint8Array>({
              start(controller) {
                controller.enqueue(new Uint8Array(70_000).fill(0x20));
              },
              cancel() {
                cacheCancelled = true;
              }
            }),
            { status: 200, headers: { "Content-Type": "application/json" } }
          ),
        put: async () => {}
      },
      fetchFn: createMockJwksFetch(
        () => [key1.publicJwk],
        () => {
          networkCalls++;
        }
      )
    }
  );
  assert.equal(cachedOk.ok, true);
  assert.equal(cacheCancelled, true);
  assert.equal(networkCalls, 1);
});

test("17. Firebase Auth validates and clamps jwksTimeoutMs for invalid and extreme values", async () => {
  const key1 = await generateTestKeyPair("kid-timeout-auth");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_timeout_auth"));

  const realSetTimeout = globalThis.setTimeout;
  const realClearTimeout = globalThis.clearTimeout;
  const cases: Array<{ readonly input: number | undefined; readonly expected: number }> = [
    { input: undefined, expected: 4000 },
    { input: Number.NaN, expected: 4000 },
    { input: Number.POSITIVE_INFINITY, expected: 4000 },
    { input: Number.NEGATIVE_INFINITY, expected: 4000 },
    { input: 0, expected: 4000 },
    { input: -250, expected: 4000 },
    { input: 1, expected: 10 },
    { input: 999_999_999, expected: 10_000 }
  ];

  for (const tc of cases) {
    const delays: number[] = [];
    globalThis.setTimeout = ((fn: (...args: unknown[]) => void, delay?: number, ...args: unknown[]) => {
      delays.push(typeof delay === "number" ? delay : 0);
      return realSetTimeout(fn, delay, ...args);
    }) as typeof setTimeout;
    globalThis.clearTimeout = ((id?: ReturnType<typeof setTimeout>) => {
      realClearTimeout(id);
    }) as typeof clearTimeout;

    try {
      const res = await verifyFirebaseAuthRequest(
        new Request("https://worker.local/v1/proxy/search", {
          headers: { Authorization: `Bearer ${jwt}` }
        }),
        {
          nowSeconds: nowSec,
          nowMs: nowSec * 1000,
          cacheStore: null,
          jwksState: createJwksCacheState(),
          jwksTimeoutMs: tc.input,
          fetchFn: createMockJwksFetch(() => [key1.publicJwk])
        }
      );
      assert.equal(res.ok, true);
      assert.equal(delays[0], tc.expected, `input=${String(tc.input)}`);
    } finally {
      globalThis.setTimeout = realSetTimeout;
      globalThis.clearTimeout = realClearTimeout;
    }
  }
});

test("18. Firebase Auth bounds stalled cacheStore.match() and cancels non-ok JWKS bodies", async () => {
  const key1 = await generateTestKeyPair("kid-cache-auth");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_cache_auth"));

  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // A. Stalled cacheStore.match() times out, falls through to network fetch, and cancels late response
    let resolveLateMatch: ((resp: Response | undefined) => void) | undefined;
    let lateBodyCancelled = false;
    let networkCalls = 0;
    const t0 = Date.now();
    const stalledCacheRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksTimeoutMs: 40,
        jwksState: createJwksCacheState(),
        cacheStore: {
          match: () =>
            new Promise<Response | undefined>((resolve) => {
              resolveLateMatch = resolve;
            }),
          put: async () => {}
        },
        fetchFn: createMockJwksFetch(
          () => [key1.publicJwk],
          () => {
            networkCalls++;
          }
        )
      }
    );
    assert.equal(stalledCacheRes.ok, true);
    assert.equal(networkCalls, 1);
    assert.equal(Date.now() - t0 < 1000, true);

    resolveLateMatch?.(
      new Response(
        new ReadableStream<Uint8Array>({
          start() {},
          cancel() {
            lateBodyCancelled = true;
          }
        }),
        { status: 200 }
      )
    );
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(lateBodyCancelled, true);

    // B. Non-ok cached response body is cancelled before falling back to network fetch
    let nonOkCacheCancelled = false;
    const nonOkCacheRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createJwksCacheState(),
        cacheStore: {
          match: async () =>
            new Response(
              new ReadableStream<Uint8Array>({
                start() {},
                cancel() {
                  nonOkCacheCancelled = true;
                }
              }),
              { status: 500 }
            ),
          put: async () => {}
        },
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(nonOkCacheRes.ok, true);
    assert.equal(nonOkCacheCancelled, true);

    // C. Non-ok network JWKS response body is cancelled cleanly (even if cancel hangs)
    let nonOkNetworkCancelled = false;
    const t1 = Date.now();
    const nonOkNetworkRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: (async () =>
          new Response(
            new ReadableStream<Uint8Array>({
              start() {},
              cancel() {
                nonOkNetworkCancelled = true;
                return new Promise<void>(() => {});
              }
            }),
            { status: 503 }
          )) as typeof fetch
      }
    );
    assert.deepEqual(nonOkNetworkRes, {
      ok: false,
      status: 503,
      error: "auth_service_unavailable"
    });
    assert.equal(nonOkNetworkCancelled, true);
    assert.equal(Date.now() - t1 < 1000, true);

    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("19. Firebase Auth bounds hanging, throwing, and late-rejecting cacheStore.put() without blocking or leaking rejections", async () => {
  const key1 = await generateTestKeyPair("kid-cache-put-auth");
  const nowSec = 1_766_000_000;
  const jwt = await signJwt(key1, buildValidPayload(nowSec, "uid_cache_put_auth"));

  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // A. Hanging cacheStore.put() settles within bounded timeout, populates isolate state, and returns ok
    const hangState = createJwksCacheState();
    const t0 = Date.now();
    const hangRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksTimeoutMs: 40,
        jwksState: hangState,
        cacheStore: {
          match: async () => undefined,
          put: () => new Promise<void>(() => {})
        },
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(hangRes.ok, true);
    assert.equal(hangState.keysByKid.size, 1);
    assert.equal(Date.now() - t0 < 500, true);

    // B. Late-rejecting cacheStore.put() settles promptly and suppresses late rejection
    let rejectLatePut: ((err: Error) => void) | undefined;
    const lateRejectRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksTimeoutMs: 30,
        jwksState: createJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: () =>
            new Promise<void>((_, reject) => {
              rejectLatePut = reject;
            })
        },
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(lateRejectRes.ok, true);
    rejectLatePut?.(new Error("late_cache_put_failure"));
    await new Promise((r) => setTimeout(r, 20));

    // C. Synchronously throwing and immediately rejecting cacheStore.put() succeed cleanly
    const syncThrowRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: () => {
            throw new Error("sync_cache_put_throw");
          }
        },
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(syncThrowRes.ok, true);

    const asyncRejectRes = await verifyFirebaseAuthRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { Authorization: `Bearer ${jwt}` }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: async () => {
            throw new Error("async_cache_put_reject");
          }
        },
        fetchFn: createMockJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(asyncRejectRes.ok, true);

    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});



