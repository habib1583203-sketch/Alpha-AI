import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import {
  APP_CHECK_HEADER_NAME,
  FIREBASE_APP_CHECK_ANDROID_APP_ID,
  FIREBASE_APP_CHECK_EXPECTED_AUDIENCE,
  FIREBASE_APP_CHECK_EXPECTED_ISSUER,
  FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
  FIREBASE_APP_CHECK_JWKS_URL,
  FIREBASE_APP_CHECK_PROJECT_NUMBER,
  MAX_APP_CHECK_CACHE_TTL_SECONDS,
  createAppCheckJwksCacheState,
  verifyAppCheckRequest,
  type VerifyAppCheckOptions
} from "../src/app-check.ts";
import {
  FIREBASE_EXPECTED_AUDIENCE,
  FIREBASE_EXPECTED_ISSUER,
  createJwksCacheState,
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

async function signAppCheckJwt(
  keyPair: TestRsaKeyPair,
  payload: Record<string, unknown>,
  headerOverrides: Record<string, unknown> = {}
): Promise<string> {
  const header: Record<string, unknown> = {
    alg: "RS256",
    typ: "JWT",
    kid: keyPair.kid,
    ...headerOverrides
  };
  if (header.kid === undefined) {
    delete header.kid;
  }
  if (header.typ === undefined) {
    delete header.typ;
  }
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

function buildValidAppCheckPayload(nowSec: number): Record<string, unknown> {
  return {
    iss: FIREBASE_APP_CHECK_EXPECTED_ISSUER,
    aud: [
      FIREBASE_APP_CHECK_EXPECTED_AUDIENCE,
      "projects/gen-lang-client-0640735706"
    ],
    sub: FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
    iat: nowSec - 30,
    exp: nowSec + 3600
  };
}

function buildValidFirebaseAuthPayload(
  nowSec: number,
  uid = "uid_alpha_test"
): Record<string, unknown> {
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

function createMockAppCheckJwksFetch(
  keysProvider: () => Array<Record<string, unknown>>,
  cacheControl = "public, max-age=3600",
  onFetch?: () => void
): typeof fetch {
  return (async (input: RequestInfo | URL): Promise<Response> => {
    const url = typeof input === "string" ? input : input.toString();
    assert.equal(url, FIREBASE_APP_CHECK_JWKS_URL);
    onFetch?.();
    return new Response(JSON.stringify({ keys: keysProvider() }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": cacheControl
      }
    });
  }) as typeof fetch;
}

function createMockAuthJwksFetch(
  keysProvider: () => Array<Record<string, unknown>>
): typeof fetch {
  return (async (): Promise<Response> => {
    return new Response(JSON.stringify({ keys: keysProvider() }), {
      status: 200,
      headers: {
        "Content-Type": "application/json",
        "Cache-Control": "public, max-age=3600"
      }
    });
  }) as typeof fetch;
}

test("1. Valid synthetic App Check token passes verification", async () => {
  const appCheckKey = await generateTestKeyPair("ac-kid-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(
    appCheckKey,
    buildValidAppCheckPayload(nowSec)
  );

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [appCheckKey.publicJwk])
    }
  );

  assert.deepEqual(res, {
    ok: true,
    context: {
      appId: FIREBASE_APP_CHECK_ANDROID_APP_ID,
      projectNumber: FIREBASE_APP_CHECK_PROJECT_NUMBER,
      issuedAt: nowSec - 30,
      expiresAt: nowSec + 3600
    }
  });
});

test("2. Missing X-Firebase-AppCheck header is rejected with 403", async () => {
  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", { method: "POST" })
  );
  assert.deepEqual(res, {
    ok: false,
    status: 403,
    error: "app_check_required"
  });
});

test("3. Malformed App Check tokens (Bearer prefix, invalid segments, bad base64, oversized) are rejected with 403 without echoing token", async () => {
  const malformedValues = [
    "Bearer some.jwt.token",
    "only.twoparts",
    "bad+chars/=.part2.part3",
    "notjson.notjson.sig",
    "a".repeat(4097)
  ];

  for (const raw of malformedValues) {
    const res = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        method: "POST",
        headers: { [APP_CHECK_HEADER_NAME]: raw }
      })
    );
    assert.equal(res.ok, false);
    if (!res.ok) {
      assert.equal(res.status, 403);
      assert.equal(res.error.includes(raw), false);
    }
  }
});

test("4. Expired App Check token is rejected with 403", async () => {
  const appCheckKey = await generateTestKeyPair("ac-exp-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(appCheckKey, {
    ...buildValidAppCheckPayload(nowSec),
    iat: nowSec - 7200,
    exp: nowSec - 1
  });

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [appCheckKey.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
});

test("5. Invalid RSA signature is rejected with 403", async () => {
  const trustedKey = await generateTestKeyPair("ac-sig-1");
  const wrongKey = await generateTestKeyPair("ac-sig-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(wrongKey, buildValidAppCheckPayload(nowSec));

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [trustedKey.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
});

test("6. Tampered App Check payload is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-tamper-1");
  const nowSec = 1_766_000_000;
  const validToken = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));
  const parts = validToken.split(".");
  const tamperedPayload = toBase64Url(
    JSON.stringify({
      ...buildValidAppCheckPayload(nowSec),
      exp: nowSec + 99999
    })
  );
  const tamperedToken = `${parts[0]}.${tamperedPayload}.${parts[2]}`;

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: tamperedToken }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
});

test("7. Wrong App Check issuer is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-iss-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, {
    ...buildValidAppCheckPayload(nowSec),
    iss: "https://firebaseappcheck.googleapis.com/999999999999"
  });

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
});

test("8. Wrong App Check audience is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-aud-1");
  const nowSec = 1_766_000_000;

  for (const badAud of [["projects/999999999999"], [], "projects/other"]) {
    const token = await signAppCheckJwt(key1, {
      ...buildValidAppCheckPayload(nowSec),
      aud: badAud
    });
    const res = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
  }
});

test("9. Wrong Android Firebase App ID (sub) is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-sub-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, {
    ...buildValidAppCheckPayload(nowSec),
    sub: "1:357860242935:android:d26ea517490fcdc5706af2"
  });

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
    }
  );
  assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
});

test("10. Invalid signing algorithms (none, HS256, RS384) are rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-alg-1");
  const nowSec = 1_766_000_000;

  for (const alg of ["none", "HS256", "RS384"]) {
    const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec), {
      alg
    });
    const res = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
  }
});

test("11. Invalid or missing typ header is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-typ-1");
  const nowSec = 1_766_000_000;

  for (const typ of [undefined, "at+jwt", "jwt"]) {
    const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec), {
      typ
    });
    const res = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
  }
});

test("12. Missing or blank kid header is rejected with 403", async () => {
  const key1 = await generateTestKeyPair("ac-kid-req-1");
  const nowSec = 1_766_000_000;

  for (const kid of [undefined, "", "   "]) {
    const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec), {
      kid
    });
    const res = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.deepEqual(res, { ok: false, status: 403, error: "app_check_invalid" });
  }
});

test("13. Unknown kid triggers bounded refresh only and cache TTL is clamped to 6 hours max", async () => {
  const key1 = await generateTestKeyPair("ac-cache-1");
  let fetchCount = 0;
  const state = createAppCheckJwksCacheState();
  const mockFetch = createMockAppCheckJwksFetch(
    () => [key1.publicJwk],
    // Upstream attempts 7 days; Worker must clamp to 6 hours (21600s)
    "public, max-age=604800",
    () => {
      fetchCount += 1;
    }
  );

  const t0 = 1_766_000_000;
  const validToken = await signAppCheckJwt(key1, buildValidAppCheckPayload(t0));
  const okRes = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: validToken }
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
  assert.equal(okRes.ok, true);
  assert.equal(fetchCount, 1);
  assert.equal(
    state.expiresAtMs,
    t0 * 1000 + MAX_APP_CHECK_CACHE_TTL_SECONDS * 1000
  );

  // First unknown kid triggers 1 forced refresh; next 4 within cooldown do not fetch
  for (let i = 0; i < 5; i++) {
    const unknownKey = await generateTestKeyPair(`ac-unknown-${i}`);
    const badToken = await signAppCheckJwt(
      unknownKey,
      buildValidAppCheckPayload(t0 + 10 + i)
    );
    const badRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: badToken }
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
    assert.deepEqual(badRes, {
      ok: false,
      status: 403,
      error: "app_check_invalid"
    });
  }
  assert.equal(fetchCount, 2);
});

test("14. App Check JWKS unavailable fails closed with 503", async () => {
  const key1 = await generateTestKeyPair("ac-down-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: (async () =>
        new Response("unavailable", { status: 503 })) as typeof fetch
    }
  );
  assert.deepEqual(res, {
    ok: false,
    status: 503,
    error: "app_check_unavailable"
  });
});

test("15. Legitimate App Check key rotation succeeds", async () => {
  const key1 = await generateTestKeyPair("ac-rot-1");
  const key2 = await generateTestKeyPair("ac-rot-2");
  let activeKeys = [key1.publicJwk];
  let fetchCount = 0;

  const state = createAppCheckJwksCacheState();
  const mockFetch = createMockAppCheckJwksFetch(
    () => activeKeys,
    "public, max-age=3600",
    () => {
      fetchCount += 1;
    }
  );

  const t0 = 1_766_000_000;
  const token1 = await signAppCheckJwt(key1, buildValidAppCheckPayload(t0));
  const res1 = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token1 }
    }),
    {
      nowSeconds: t0,
      nowMs: t0 * 1000,
      cacheStore: null,
      jwksState: state,
      fetchFn: mockFetch
    }
  );
  assert.equal(res1.ok, true);
  assert.equal(fetchCount, 1);

  activeKeys = [key1.publicJwk, key2.publicJwk];
  const token2 = await signAppCheckJwt(key2, buildValidAppCheckPayload(t0 + 10));
  const res2 = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token2 }
    }),
    {
      nowSeconds: t0 + 10,
      nowMs: (t0 + 10) * 1000,
      cacheStore: null,
      jwksState: state,
      fetchFn: mockFetch
    }
  );
  assert.equal(res2.ok, true);
  assert.equal(fetchCount, 2);
});

test("16. Valid Firebase Auth + invalid App Check returns 403 and hides Auth UID/tokens", async () => {
  const authKey = await generateTestKeyPair("combo-auth-1");
  const appCheckKey = await generateTestKeyPair("combo-ac-1");
  const wrongAppKey = await generateTestKeyPair("combo-ac-wrong");
  const nowSec = 1_766_000_000;

  const authJwt = await signAppCheckJwt(
    authKey,
    buildValidFirebaseAuthPayload(nowSec, "uid_secret_16"),
    { typ: "JWT" }
  );
  const badAppCheckJwt = await signAppCheckJwt(
    wrongAppKey,
    buildValidAppCheckPayload(nowSec)
  );

  const authOpts: VerifyFirebaseAuthOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createJwksCacheState(),
    fetchFn: createMockAuthJwksFetch(() => [authKey.publicJwk])
  };
  const appCheckOpts: VerifyAppCheckOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createAppCheckJwksCacheState(),
    fetchFn: createMockAppCheckJwksFetch(() => [appCheckKey.publicJwk])
  };

  const res = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        [APP_CHECK_HEADER_NAME]: badAppCheckJwt,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.1"
      },
      body: JSON.stringify({ query: "test" })
    }),
    { env: createMockPhaseDEnv(), auth: authOpts, appCheck: appCheckOpts }
  );

  assert.equal(res.status, 403);
  const text = await res.text();
  assert.equal(text.includes("uid_secret_16"), false);
  assert.equal(text.includes(authJwt), false);
  assert.equal(text.includes(badAppCheckJwt), false);
});

test("17. Invalid Firebase Auth + valid App Check returns 401 before App Check", async () => {
  const authKey = await generateTestKeyPair("combo-auth-17");
  const appCheckKey = await generateTestKeyPair("combo-ac-17");
  const nowSec = 1_766_000_000;

  const validAppCheckJwt = await signAppCheckJwt(
    appCheckKey,
    buildValidAppCheckPayload(nowSec)
  );

  let appCheckJwksFetched = false;
  const authOpts: VerifyFirebaseAuthOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createJwksCacheState(),
    fetchFn: createMockAuthJwksFetch(() => [authKey.publicJwk])
  };
  const appCheckOpts: VerifyAppCheckOptions = {
    nowSeconds: nowSec,
    nowMs: nowSec * 1000,
    cacheStore: null,
    jwksState: createAppCheckJwksCacheState(),
    fetchFn: createMockAppCheckJwksFetch(
      () => [appCheckKey.publicJwk],
      "public, max-age=3600",
      () => {
        appCheckJwksFetched = true;
      }
    )
  };

  const res = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search", {
      method: "POST",
      headers: {
        Authorization: "Bearer invalid.jwt.token",
        [APP_CHECK_HEADER_NAME]: validAppCheckJwt,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.1"
      },
      body: JSON.stringify({ query: "test" })
    }),
    { env: createMockPhaseDEnv(), auth: authOpts, appCheck: appCheckOpts }
  );

  assert.equal(res.status, 401);
  assert.equal(appCheckJwksFetched, false);
});

test("18. Valid Auth + valid App Check passes both checks, returns temporary 501, and GET /health stays public", async () => {
  const authKey = await generateTestKeyPair("combo-auth-18");
  const appCheckKey = await generateTestKeyPair("combo-ac-18");
  const nowSec = 1_766_000_000;

  const authJwt = await signAppCheckJwt(
    authKey,
    buildValidFirebaseAuthPayload(nowSec, "uid_secret_18")
  );
  const appCheckJwt = await signAppCheckJwt(
    appCheckKey,
    buildValidAppCheckPayload(nowSec)
  );

  const res = await handleWorkerRequest(
    new Request("https://worker.local/v1/proxy/search?uid=attacker", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${authJwt}`,
        [APP_CHECK_HEADER_NAME]: appCheckJwt,
        "Content-Type": "application/json",
        "CF-Connecting-IP": "198.51.100.1"
      },
      body: JSON.stringify({ query: "hello" })
    }),
    {
      env: createMockPhaseDEnv(),
      auth: {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createJwksCacheState(),
        fetchFn: createMockAuthJwksFetch(() => [authKey.publicJwk])
      },
      appCheck: {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
        fetchFn: createMockAppCheckJwksFetch(() => [appCheckKey.publicJwk])
      }
    }
  );

  assert.equal(res.status, 501);
  const text = await res.text();
  assert.equal(text.includes("uid_secret_18"), false);
  assert.equal(text.includes(FIREBASE_APP_CHECK_ANDROID_APP_ID), false);
  assert.equal(text.includes(authJwt), false);
  assert.equal(text.includes(appCheckJwt), false);

  const healthRes = await handleWorkerRequest(
    new Request("https://worker.local/health", { method: "GET" })
  );
  assert.equal(healthRes.status, 200);
});

test("19. Oversized App Check JWKS response (>64 KB) is cancelled and fails closed with 503 (L-9)", async () => {
  const key1 = await generateTestKeyPair("ac-oversize-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));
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

  const res = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
      fetchFn: oversizedFetch
    }
  );
  assert.deepEqual(res, {
    ok: false,
    status: 503,
    error: "app_check_unavailable"
  });
  assert.equal(cancelled, true);
});

test("20. App Check JWKS reader enforces Content-Length precheck, bounded cancel, abort timeout, and cached size cap (L-12)", async () => {
  const key1 = await generateTestKeyPair("ac-l12-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));

  // A. Bodyless response with Content-Length > 64 KB rejected before response.text()
  let textCalled = false;
  const bodylessRes = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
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
    error: "app_check_unavailable"
  });
  assert.equal(textCalled, false);

  // B. Oversized streamed JWKS with non-resolving cancel() returns 503 promptly
  const t0 = Date.now();
  const hangCancelRes = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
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
    error: "app_check_unavailable"
  });
  assert.equal(Date.now() - t0 < 1500, true);

  // C. Stalled JWKS body aborts at jwksTimeoutMs and fails closed with 503
  const stalledRes = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      cacheStore: null,
      jwksState: createAppCheckJwksCacheState(),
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
    error: "app_check_unavailable"
  });

  // D. Oversized cached JWKS response (>64 KB) is skipped and falls through to network fetch
  let networkCalls = 0;
  let cacheCancelled = false;
  const cachedOk = await verifyAppCheckRequest(
    new Request("https://worker.local/v1/proxy/search", {
      headers: { [APP_CHECK_HEADER_NAME]: token }
    }),
    {
      nowSeconds: nowSec,
      nowMs: nowSec * 1000,
      jwksState: createAppCheckJwksCacheState(),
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
      fetchFn: createMockAppCheckJwksFetch(
        () => [key1.publicJwk],
        "public, max-age=3600",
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

test("21. App Check validates and clamps jwksTimeoutMs for invalid and extreme values", async () => {
  const key1 = await generateTestKeyPair("ac-timeout-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));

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
      const res = await verifyAppCheckRequest(
        new Request("https://worker.local/v1/proxy/search", {
          headers: { [APP_CHECK_HEADER_NAME]: token }
        }),
        {
          nowSeconds: nowSec,
          nowMs: nowSec * 1000,
          cacheStore: null,
          jwksState: createAppCheckJwksCacheState(),
          jwksTimeoutMs: tc.input,
          fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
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

test("22. App Check bounds stalled cacheStore.match() and cancels non-ok JWKS bodies", async () => {
  const key1 = await generateTestKeyPair("ac-cache-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));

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
    const stalledCacheRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksTimeoutMs: 40,
        jwksState: createAppCheckJwksCacheState(),
        cacheStore: {
          match: () =>
            new Promise<Response | undefined>((resolve) => {
              resolveLateMatch = resolve;
            }),
          put: async () => {}
        },
        fetchFn: createMockAppCheckJwksFetch(
          () => [key1.publicJwk],
          "public, max-age=3600",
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
    const nonOkCacheRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createAppCheckJwksCacheState(),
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
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(nonOkCacheRes.ok, true);
    assert.equal(nonOkCacheCancelled, true);

    // C. Non-ok network JWKS response body is cancelled cleanly (even if cancel hangs)
    let nonOkNetworkCancelled = false;
    const t1 = Date.now();
    const nonOkNetworkRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        cacheStore: null,
        jwksState: createAppCheckJwksCacheState(),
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
      error: "app_check_unavailable"
    });
    assert.equal(nonOkNetworkCancelled, true);
    assert.equal(Date.now() - t1 < 1000, true);

    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});

test("23. App Check bounds hanging, throwing, and late-rejecting cacheStore.put() without blocking or leaking rejections", async () => {
  const key1 = await generateTestKeyPair("ac-cache-put-1");
  const nowSec = 1_766_000_000;
  const token = await signAppCheckJwt(key1, buildValidAppCheckPayload(nowSec));

  const unhandled: unknown[] = [];
  const onUnhandled = (reason: unknown) => {
    unhandled.push(reason);
  };
  process.on("unhandledRejection", onUnhandled);
  try {
    // A. Hanging cacheStore.put() settles within bounded timeout, populates isolate state, and returns ok
    const hangState = createAppCheckJwksCacheState();
    const t0 = Date.now();
    const hangRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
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
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(hangRes.ok, true);
    assert.equal(hangState.keysByKid.size, 1);
    assert.equal(Date.now() - t0 < 500, true);

    // B. Late-rejecting cacheStore.put() settles promptly and suppresses late rejection
    let rejectLatePut: ((err: Error) => void) | undefined;
    const lateRejectRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksTimeoutMs: 30,
        jwksState: createAppCheckJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: () =>
            new Promise<void>((_, reject) => {
              rejectLatePut = reject;
            })
        },
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(lateRejectRes.ok, true);
    rejectLatePut?.(new Error("late_ac_cache_put_failure"));
    await new Promise((r) => setTimeout(r, 20));

    // C. Synchronously throwing and immediately rejecting cacheStore.put() succeed cleanly
    const syncThrowRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createAppCheckJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: () => {
            throw new Error("sync_ac_cache_put_throw");
          }
        },
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(syncThrowRes.ok, true);

    const asyncRejectRes = await verifyAppCheckRequest(
      new Request("https://worker.local/v1/proxy/search", {
        headers: { [APP_CHECK_HEADER_NAME]: token }
      }),
      {
        nowSeconds: nowSec,
        nowMs: nowSec * 1000,
        jwksState: createAppCheckJwksCacheState(),
        cacheStore: {
          match: async () => undefined,
          put: async () => {
            throw new Error("async_ac_cache_put_reject");
          }
        },
        fetchFn: createMockAppCheckJwksFetch(() => [key1.publicJwk])
      }
    );
    assert.equal(asyncRejectRes.ok, true);

    assert.equal(unhandled.length, 0);
  } finally {
    process.off("unhandledRejection", onUnhandled);
  }
});



