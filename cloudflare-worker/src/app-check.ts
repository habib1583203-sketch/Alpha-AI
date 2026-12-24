import {
  DEFAULT_CACHE_PUT_TIMEOUT_MS,
  cancelWithTimeout,
  raceWithAbort,
  readBoundedTextResponse,
  settleWithTimeout
} from "./bounded-stream.ts";

export const FIREBASE_APP_CHECK_PROJECT_NUMBER = "357860242935";
export const FIREBASE_APP_CHECK_ANDROID_APP_ID =
  "1:357860242935:android:85d849c1c9b82c4a706af2";
export const FIREBASE_APP_CHECK_JWKS_URL =
  "https://firebaseappcheck.googleapis.com/v1/jwks";
export const FIREBASE_APP_CHECK_EXPECTED_ISSUER =
  "https://firebaseappcheck.googleapis.com/357860242935";
export const FIREBASE_APP_CHECK_EXPECTED_AUDIENCE = "projects/357860242935";
export const FIREBASE_APP_CHECK_EXPECTED_SUBJECT =
  "1:357860242935:android:85d849c1c9b82c4a706af2";

export const APP_CHECK_HEADER_NAME = "X-Firebase-AppCheck";

const MAX_APP_CHECK_TOKEN_LENGTH = 4096;
const MAX_KID_LENGTH = 128;
const MAX_CLOCK_SKEW_SECONDS = 30;
const DEFAULT_JWKS_TIMEOUT_MS = 4000;
const MIN_JWKS_TIMEOUT_MS = 10;
const MAX_JWKS_TIMEOUT_MS = 10_000;
const MIN_CACHE_TTL_SECONDS = 60;
// Official Firebase App Check docs recommend caching JWKS for at most 6 hours.
export const MAX_APP_CHECK_CACHE_TTL_SECONDS = 6 * 60 * 60;
const DEFAULT_APP_CHECK_CACHE_TTL_SECONDS = 6 * 60 * 60;
const DEFAULT_UNKNOWN_KID_REFRESH_COOLDOWN_MS = 60_000;
const MAX_JWKS_RESPONSE_BYTES = 65_536; // 64 KB cap for App Check JWKS payload

const BASE64URL_SEGMENT_REGEX = /^[A-Za-z0-9_-]+$/;
const PRINTABLE_ASCII_NO_SPACE_REGEX = /^[\x21-\x7E]+$/;

/**
 * Note on Replay Protection:
 * Cryptographic JWKS validation verifies app attestation and expiration,
 * NOT server-side single-use consumption (`consume: true`). Standard App Check
 * tokens can be reused until expiration. Official limited-use token consumption
 * requires Firebase Admin SDK or Google's IAM-authenticated verifyAppCheckToken API.
 */
export interface VerifiedAppCheckContext {
  readonly appId: string;
  readonly projectNumber: string;
  readonly issuedAt: number;
  readonly expiresAt: number;
  /**
   * Optional verified JWT ID (`jti`) claim, present only when the token includes
   * a valid non-empty string `jti` (<= 256 chars). Missing `jti` does NOT provide
   * replay protection, and Worker-local `jti` tracking is NOT equivalent to
   * Google's official `verifyAppCheckToken` (`consume: true`).
   */
  readonly jti?: string;
}

export type AppCheckVerificationResult =
  | { readonly ok: true; readonly context: VerifiedAppCheckContext }
  | {
      readonly ok: false;
      readonly status: 403 | 503;
      readonly error: string;
    };

export interface AppCheckEdgeCacheLike {
  match(request: string): Promise<Response | undefined>;
  put(request: string, response: Response): Promise<void>;
}

interface JwkKeyEntry {
  readonly kty?: unknown;
  readonly alg?: unknown;
  readonly use?: unknown;
  readonly kid?: unknown;
  readonly n?: unknown;
  readonly e?: unknown;
}

interface JwksLoadResult {
  readonly ok: boolean;
  readonly keys: Map<string, CryptoKey>;
}

export interface AppCheckJwksCacheState {
  keysByKid: Map<string, CryptoKey>;
  expiresAtMs: number;
  lastForcedRefreshAttemptMs: number;
  inFlightLoad: Promise<JwksLoadResult> | null;
}

export function createAppCheckJwksCacheState(): AppCheckJwksCacheState {
  return {
    keysByKid: new Map<string, CryptoKey>(),
    expiresAtMs: 0,
    lastForcedRefreshAttemptMs: Number.NEGATIVE_INFINITY,
    inFlightLoad: null
  };
}

const defaultAppCheckJwksCacheState = createAppCheckJwksCacheState();

export interface VerifyAppCheckOptions {
  readonly nowSeconds?: number;
  readonly nowMs?: number;
  readonly fetchFn?: typeof fetch;
  readonly cacheStore?: AppCheckEdgeCacheLike | null;
  readonly jwksState?: AppCheckJwksCacheState;
  readonly jwksTimeoutMs?: number;
  readonly unknownKidRefreshCooldownMs?: number;
  readonly defaultCacheTtlSeconds?: number;
}

function getDefaultEdgeCache(): AppCheckEdgeCacheLike | null {
  const maybeGlobal = globalThis as unknown as {
    caches?: { default?: AppCheckEdgeCacheLike };
  };
  return maybeGlobal.caches?.default ?? null;
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function decodeBase64UrlToBytes(segment: string): Uint8Array | null {
  if (!segment || !BASE64URL_SEGMENT_REGEX.test(segment)) {
    return null;
  }
  const mod = segment.length % 4;
  if (mod === 1) {
    return null;
  }
  const padded =
    segment.replace(/-/g, "+").replace(/_/g, "/") +
    (mod === 0 ? "" : "=".repeat(4 - mod));
  try {
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i);
    }
    return bytes;
  } catch {
    return null;
  }
}

function decodeJsonSegment(segment: string): Record<string, unknown> | null {
  const bytes = decodeBase64UrlToBytes(segment);
  if (!bytes) {
    return null;
  }
  try {
    const jsonText = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes);
    const parsed: unknown = JSON.parse(jsonText);
    return isPlainRecord(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

/**
 * Extracts raw App Check JWT strictly from X-Firebase-AppCheck without Bearer prefix.
 */
function extractAppCheckToken(request: Request): string | null {
  const headerValue = request.headers.get(APP_CHECK_HEADER_NAME);
  if (!headerValue) {
    return null;
  }
  const trimmed = headerValue.trim();
  if (
    !trimmed ||
    trimmed.length > MAX_APP_CHECK_TOKEN_LENGTH ||
    /\s/.test(trimmed)
  ) {
    return null;
  }
  return trimmed;
}

function parseAppCheckCacheMaxAgeSeconds(
  cacheControlHeader: string | null,
  fallbackSeconds: number
): number {
  const clampedFallback = Math.min(
    Math.max(fallbackSeconds, MIN_CACHE_TTL_SECONDS),
    MAX_APP_CHECK_CACHE_TTL_SECONDS
  );
  if (!cacheControlHeader) {
    return clampedFallback;
  }
  if (/\bno-store\b/i.test(cacheControlHeader)) {
    return 0;
  }
  const match = /\bmax-age\s*=\s*(\d+)\b/i.exec(cacheControlHeader);
  if (!match) {
    return clampedFallback;
  }
  const parsed = Number.parseInt(match[1], 10);
  if (!Number.isFinite(parsed) || parsed <= 0) {
    return 0;
  }
  return Math.min(
    Math.max(parsed, MIN_CACHE_TTL_SECONDS),
    MAX_APP_CHECK_CACHE_TTL_SECONDS
  );
}

async function importAppCheckJwksKeys(
  rawPayload: unknown
): Promise<Map<string, CryptoKey>> {
  const imported = new Map<string, CryptoKey>();
  if (!isPlainRecord(rawPayload) || !Array.isArray(rawPayload.keys)) {
    return imported;
  }

  for (const candidate of rawPayload.keys) {
    if (!isPlainRecord(candidate)) {
      continue;
    }
    const entry = candidate as JwkKeyEntry;
    if (entry.kty !== "RSA") {
      continue;
    }
    if (entry.alg !== undefined && entry.alg !== "RS256") {
      continue;
    }
    if (entry.use !== undefined && entry.use !== "sig") {
      continue;
    }
    if (
      typeof entry.kid !== "string" ||
      entry.kid.length === 0 ||
      entry.kid.length > MAX_KID_LENGTH
    ) {
      continue;
    }
    if (typeof entry.n !== "string" || typeof entry.e !== "string") {
      continue;
    }

    try {
      const key = await crypto.subtle.importKey(
        "jwk",
        {
          kty: "RSA",
          n: entry.n,
          e: entry.e,
          alg: "RS256",
          ext: true
        },
        {
          name: "RSASSA-PKCS1-v1_5",
          hash: "SHA-256"
        },
        false,
        ["verify"]
      );
      imported.set(entry.kid, key);
    } catch {
      // Skip malformed individual key entries; require at least one valid RSA key overall.
    }
  }

  return imported;
}

function resolveAppCheckJwksTimeoutMs(rawTimeoutMs: number | undefined): number {
  if (
    typeof rawTimeoutMs !== "number" ||
    !Number.isFinite(rawTimeoutMs) ||
    rawTimeoutMs <= 0
  ) {
    return DEFAULT_JWKS_TIMEOUT_MS;
  }
  return Math.min(Math.max(MIN_JWKS_TIMEOUT_MS, rawTimeoutMs), MAX_JWKS_TIMEOUT_MS);
}

async function fetchAppCheckJwksFromNetwork(
  fetchFn: typeof fetch,
  timeoutMs: number,
  defaultTtlSeconds: number,
  cacheStore: AppCheckEdgeCacheLike | null
): Promise<{ ok: boolean; keys: Map<string, CryptoKey>; ttlSeconds: number }> {
  const safeTimeoutMs = resolveAppCheckJwksTimeoutMs(timeoutMs);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), safeTimeoutMs);
  try {
    const response = await fetchFn(FIREBASE_APP_CHECK_JWKS_URL, {
      method: "GET",
      headers: { Accept: "application/json" },
      redirect: "error",
      signal: controller.signal
    });
    if (!response.ok) {
      if (response.body) {
        await cancelWithTimeout(() => response.body!.cancel());
      }
      return { ok: false, keys: new Map(), ttlSeconds: 0 };
    }

    const bodyResult = await readBoundedTextResponse(
      response,
      MAX_JWKS_RESPONSE_BYTES,
      controller.signal
    );
    if (!bodyResult.ok) {
      return { ok: false, keys: new Map(), ttlSeconds: 0 };
    }
    const bodyText = bodyResult.text;
    let parsed: unknown;
    try {
      parsed = JSON.parse(bodyText);
    } catch {
      return { ok: false, keys: new Map(), ttlSeconds: 0 };
    }

    const keys = await importAppCheckJwksKeys(parsed);
    if (keys.size === 0) {
      return { ok: false, keys: new Map(), ttlSeconds: 0 };
    }

    const ttlSeconds = parseAppCheckCacheMaxAgeSeconds(
      response.headers.get("Cache-Control"),
      defaultTtlSeconds
    );

    if (cacheStore && ttlSeconds > 0) {
      const cachePutTimeoutMs = Math.min(safeTimeoutMs, DEFAULT_CACHE_PUT_TIMEOUT_MS);
      await settleWithTimeout(
        () =>
          cacheStore.put(
            FIREBASE_APP_CHECK_JWKS_URL,
            new Response(bodyText, {
              status: 200,
              headers: {
                "Content-Type": "application/json; charset=utf-8",
                "Cache-Control": `public, max-age=${ttlSeconds}`
              }
            })
          ),
        cachePutTimeoutMs
      );
    }

    return { ok: true, keys, ttlSeconds };
  } catch {
    return { ok: false, keys: new Map(), ttlSeconds: 0 };
  } finally {
    clearTimeout(timer);
  }
}

async function loadAppCheckJwksKeys(
  state: AppCheckJwksCacheState,
  nowMs: number,
  forceNetworkRefresh: boolean,
  options: VerifyAppCheckOptions
): Promise<JwksLoadResult> {
  if (!forceNetworkRefresh && state.keysByKid.size > 0 && nowMs < state.expiresAtMs) {
    return { ok: true, keys: state.keysByKid };
  }

  if (state.inFlightLoad) {
    return state.inFlightLoad;
  }

  const fetchFn = options.fetchFn ?? globalThis.fetch;
  const cacheStore =
    options.cacheStore === undefined ? getDefaultEdgeCache() : options.cacheStore;
  const timeoutMs = resolveAppCheckJwksTimeoutMs(options.jwksTimeoutMs);
  const defaultTtlSeconds =
    options.defaultCacheTtlSeconds ?? DEFAULT_APP_CHECK_CACHE_TTL_SECONDS;

  const loadPromise = (async (): Promise<JwksLoadResult> => {
    if (!forceNetworkRefresh && cacheStore) {
      let matchTimedOut = false;
      const cacheController = new AbortController();
      const cacheTimer = setTimeout(() => {
        matchTimedOut = true;
        cacheController.abort();
      }, timeoutMs);
      try {
        const matchPromise = Promise.resolve().then(() =>
          cacheStore.match(FIREBASE_APP_CHECK_JWKS_URL)
        );
        matchPromise.then(
          (lateResp) => {
            if (matchTimedOut && lateResp?.body) {
              void cancelWithTimeout(() => lateResp.body!.cancel());
            }
          },
          () => {}
        );
        const matchResult = await raceWithAbort(matchPromise, cacheController.signal);
        if (!matchResult.aborted && matchResult.value) {
          const cachedResp = matchResult.value;
          if (!cachedResp.ok) {
            if (cachedResp.body) {
              await cancelWithTimeout(() => cachedResp.body!.cancel());
            }
          } else {
            const cachedRead = await readBoundedTextResponse(
              cachedResp,
              MAX_JWKS_RESPONSE_BYTES,
              cacheController.signal
            );
            if (cachedRead.ok) {
              const cachedJson: unknown = JSON.parse(cachedRead.text);
              const cachedKeys = await importAppCheckJwksKeys(cachedJson);
              if (cachedKeys.size > 0) {
                const ttlSeconds = parseAppCheckCacheMaxAgeSeconds(
                  cachedResp.headers.get("Cache-Control"),
                  defaultTtlSeconds
                );
                state.keysByKid = cachedKeys;
                state.expiresAtMs = nowMs + ttlSeconds * 1000;
                return { ok: true, keys: cachedKeys };
              }
            }
          }
        }
      } catch {
        // Fall through to network fetch on cache read error.
      } finally {
        clearTimeout(cacheTimer);
      }
    }

    const fetched = await fetchAppCheckJwksFromNetwork(
      fetchFn,
      timeoutMs,
      defaultTtlSeconds,
      cacheStore
    );
    if (!fetched.ok) {
      return { ok: false, keys: new Map() };
    }

    state.keysByKid = fetched.keys;
    state.expiresAtMs =
      fetched.ttlSeconds > 0 ? nowMs + fetched.ttlSeconds * 1000 : nowMs;
    return { ok: true, keys: fetched.keys };
  })();

  state.inFlightLoad = loadPromise;
  try {
    return await loadPromise;
  } finally {
    state.inFlightLoad = null;
  }
}

function hasExpectedAudience(audClaim: unknown): boolean {
  if (typeof audClaim === "string") {
    return audClaim === FIREBASE_APP_CHECK_EXPECTED_AUDIENCE;
  }
  if (Array.isArray(audClaim)) {
    return audClaim.some(
      (entry) =>
        typeof entry === "string" &&
        entry === FIREBASE_APP_CHECK_EXPECTED_AUDIENCE
    );
  }
  return false;
}

export async function verifyAppCheckRequest(
  request: Request,
  options: VerifyAppCheckOptions = {}
): Promise<AppCheckVerificationResult> {
  const token = extractAppCheckToken(request);
  if (!token) {
    return { ok: false, status: 403, error: "app_check_required" };
  }

  const segments = token.split(".");
  if (segments.length !== 3) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const [encodedHeader, encodedPayload, encodedSignature] = segments;
  if (
    !BASE64URL_SEGMENT_REGEX.test(encodedHeader) ||
    !BASE64URL_SEGMENT_REGEX.test(encodedPayload) ||
    !BASE64URL_SEGMENT_REGEX.test(encodedSignature)
  ) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const header = decodeJsonSegment(encodedHeader);
  const payload = decodeJsonSegment(encodedPayload);
  const signatureBytes = decodeBase64UrlToBytes(encodedSignature);
  if (!header || !payload || !signatureBytes) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  if (header.alg !== "RS256" || header.typ !== "JWT") {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const kid = header.kid;
  if (
    typeof kid !== "string" ||
    kid.length === 0 ||
    kid.length > MAX_KID_LENGTH ||
    !PRINTABLE_ASCII_NO_SPACE_REGEX.test(kid)
  ) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const nowMs = options.nowMs ?? Date.now();
  const nowSeconds = options.nowSeconds ?? Math.floor(nowMs / 1000);
  const state = options.jwksState ?? defaultAppCheckJwksCacheState;
  const cooldownMs =
    options.unknownKidRefreshCooldownMs ?? DEFAULT_UNKNOWN_KID_REFRESH_COOLDOWN_MS;

  const initialLoad = await loadAppCheckJwksKeys(state, nowMs, false, options);
  if (!initialLoad.ok) {
    return { ok: false, status: 503, error: "app_check_unavailable" };
  }

  let verifyKey = initialLoad.keys.get(kid);
  if (!verifyKey) {
    if (nowMs - state.lastForcedRefreshAttemptMs < cooldownMs) {
      return { ok: false, status: 403, error: "app_check_invalid" };
    }
    state.lastForcedRefreshAttemptMs = nowMs;
    const refreshed = await loadAppCheckJwksKeys(state, nowMs, true, options);
    if (!refreshed.ok) {
      return { ok: false, status: 503, error: "app_check_unavailable" };
    }
    verifyKey = refreshed.keys.get(kid);
    if (!verifyKey) {
      return { ok: false, status: 403, error: "app_check_invalid" };
    }
  }

  const signingInput = new TextEncoder().encode(`${encodedHeader}.${encodedPayload}`);
  let signatureValid = false;
  try {
    signatureValid = await crypto.subtle.verify(
      "RSASSA-PKCS1-v1_5",
      verifyKey,
      signatureBytes,
      signingInput
    );
  } catch {
    signatureValid = false;
  }

  if (!signatureValid) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  if (payload.iss !== FIREBASE_APP_CHECK_EXPECTED_ISSUER) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  if (!hasExpectedAudience(payload.aud)) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  if (payload.sub !== FIREBASE_APP_CHECK_EXPECTED_SUBJECT) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const exp = payload.exp;
  const iat = payload.iat;

  if (typeof exp !== "number" || !Number.isFinite(exp) || exp <= nowSeconds) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  if (
    typeof iat !== "number" ||
    !Number.isFinite(iat) ||
    iat <= 0 ||
    iat > nowSeconds + MAX_CLOCK_SKEW_SECONDS ||
    iat > exp
  ) {
    return { ok: false, status: 403, error: "app_check_invalid" };
  }

  const context: VerifiedAppCheckContext =
    typeof payload.jti === "string" &&
    payload.jti.length > 0 &&
    payload.jti.length <= 256
      ? {
          appId: FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
          projectNumber: FIREBASE_APP_CHECK_PROJECT_NUMBER,
          issuedAt: iat,
          expiresAt: exp,
          jti: payload.jti
        }
      : {
          appId: FIREBASE_APP_CHECK_EXPECTED_SUBJECT,
          projectNumber: FIREBASE_APP_CHECK_PROJECT_NUMBER,
          issuedAt: iat,
          expiresAt: exp
        };

  return {
    ok: true,
    context
  };
}
