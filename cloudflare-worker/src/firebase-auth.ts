import {
  DEFAULT_CACHE_PUT_TIMEOUT_MS,
  cancelWithTimeout,
  raceWithAbort,
  readBoundedTextResponse,
  settleWithTimeout
} from "./bounded-stream.ts";

export const FIREBASE_PROJECT_ID = "gen-lang-client-0640735706";
export const FIREBASE_EXPECTED_ISSUER =
  "https://securetoken.google.com/gen-lang-client-0640735706";
export const FIREBASE_EXPECTED_AUDIENCE = "gen-lang-client-0640735706";
export const FIREBASE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

const MAX_AUTH_HEADER_BYTES = 8192;
const MAX_TOKEN_LENGTH = 4096;
const MAX_UID_LENGTH = 128;
const MAX_KID_LENGTH = 128;
const MAX_CLOCK_SKEW_SECONDS = 30;
const DEFAULT_JWKS_TIMEOUT_MS = 4000;
const MIN_JWKS_TIMEOUT_MS = 10;
const MAX_JWKS_TIMEOUT_MS = 10_000;
const DEFAULT_CACHE_TTL_SECONDS = 3600;
const MIN_CACHE_TTL_SECONDS = 60;
const MAX_CACHE_TTL_SECONDS = 86400;
const DEFAULT_UNKNOWN_KID_REFRESH_COOLDOWN_MS = 60_000;
const MAX_JWKS_RESPONSE_BYTES = 65_536; // 64 KB cap for Google JWKS payload

const BASE64URL_SEGMENT_REGEX = /^[A-Za-z0-9_-]+$/;
const PRINTABLE_ASCII_NO_SPACE_REGEX = /^[\x21-\x7E]+$/;

export interface VerifiedFirebaseAuthContext {
  readonly uid: string;
  readonly signInProvider: "google.com";
  readonly emailVerified: true;
  readonly issuedAt: number;
  readonly authTime: number;
  readonly expiresAt: number;
}

export type AuthVerificationResult =
  | { readonly ok: true; readonly context: VerifiedFirebaseAuthContext }
  | {
      readonly ok: false;
      readonly status: 401 | 503;
      readonly error: string;
    };

export interface EdgeCacheLike {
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

export interface JwksCacheState {
  keysByKid: Map<string, CryptoKey>;
  expiresAtMs: number;
  lastForcedRefreshAttemptMs: number;
  inFlightLoad: Promise<JwksLoadResult> | null;
}

export function createJwksCacheState(): JwksCacheState {
  return {
    keysByKid: new Map<string, CryptoKey>(),
    expiresAtMs: 0,
    lastForcedRefreshAttemptMs: Number.NEGATIVE_INFINITY,
    inFlightLoad: null
  };
}

const defaultJwksCacheState = createJwksCacheState();

export interface VerifyFirebaseAuthOptions {
  readonly nowSeconds?: number;
  readonly nowMs?: number;
  readonly fetchFn?: typeof fetch;
  readonly cacheStore?: EdgeCacheLike | null;
  readonly jwksState?: JwksCacheState;
  readonly jwksTimeoutMs?: number;
  readonly unknownKidRefreshCooldownMs?: number;
  readonly defaultCacheTtlSeconds?: number;
}

function getDefaultEdgeCache(): EdgeCacheLike | null {
  const maybeGlobal = globalThis as unknown as {
    caches?: { default?: EdgeCacheLike };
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

function extractBearerToken(request: Request): string | null {
  const authHeader = request.headers.get("Authorization");
  if (!authHeader || authHeader.length > MAX_AUTH_HEADER_BYTES) {
    return null;
  }
  const trimmed = authHeader.trim();
  const parts = trimmed.split(/\s+/);
  if (parts.length !== 2) {
    return null;
  }
  if (parts[0].toLowerCase() !== "bearer") {
    return null;
  }
  const token = parts[1];
  if (!token || token.length > MAX_TOKEN_LENGTH) {
    return null;
  }
  return token;
}

function parseCacheMaxAgeSeconds(
  cacheControlHeader: string | null,
  fallbackSeconds: number
): number {
  if (!cacheControlHeader) {
    return fallbackSeconds;
  }
  if (/\bno-store\b/i.test(cacheControlHeader)) {
    return 0;
  }
  const match = /\bmax-age\s*=\s*(\d+)\b/i.exec(cacheControlHeader);
  if (!match) {
    return fallbackSeconds;
  }
  const parsed = Number.parseInt(match[1], 10);
  if (!Number.isFinite(parsed) || parsed <= 0) {
    return 0;
  }
  return Math.min(Math.max(parsed, MIN_CACHE_TTL_SECONDS), MAX_CACHE_TTL_SECONDS);
}

async function importJwksKeys(rawPayload: unknown): Promise<Map<string, CryptoKey>> {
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
      // Skip malformed individual JWK entries; require at least one valid key overall.
    }
  }

  return imported;
}

function resolveJwksTimeoutMs(rawTimeoutMs: number | undefined): number {
  if (
    typeof rawTimeoutMs !== "number" ||
    !Number.isFinite(rawTimeoutMs) ||
    rawTimeoutMs <= 0
  ) {
    return DEFAULT_JWKS_TIMEOUT_MS;
  }
  return Math.min(Math.max(MIN_JWKS_TIMEOUT_MS, rawTimeoutMs), MAX_JWKS_TIMEOUT_MS);
}

async function fetchJwksFromNetwork(
  fetchFn: typeof fetch,
  timeoutMs: number,
  defaultTtlSeconds: number,
  cacheStore: EdgeCacheLike | null
): Promise<{ ok: boolean; keys: Map<string, CryptoKey>; ttlSeconds: number }> {
  const safeTimeoutMs = resolveJwksTimeoutMs(timeoutMs);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), safeTimeoutMs);
  try {
    const response = await fetchFn(FIREBASE_JWKS_URL, {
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

    const keys = await importJwksKeys(parsed);
    if (keys.size === 0) {
      return { ok: false, keys: new Map(), ttlSeconds: 0 };
    }

    const ttlSeconds = parseCacheMaxAgeSeconds(
      response.headers.get("Cache-Control"),
      defaultTtlSeconds
    );

    if (cacheStore && ttlSeconds > 0) {
      const cachePutTimeoutMs = Math.min(safeTimeoutMs, DEFAULT_CACHE_PUT_TIMEOUT_MS);
      await settleWithTimeout(
        () =>
          cacheStore.put(
            FIREBASE_JWKS_URL,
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

async function loadJwksKeys(
  state: JwksCacheState,
  nowMs: number,
  forceNetworkRefresh: boolean,
  options: VerifyFirebaseAuthOptions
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
  const timeoutMs = resolveJwksTimeoutMs(options.jwksTimeoutMs);
  const defaultTtlSeconds =
    options.defaultCacheTtlSeconds ?? DEFAULT_CACHE_TTL_SECONDS;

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
          cacheStore.match(FIREBASE_JWKS_URL)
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
              const cachedKeys = await importJwksKeys(cachedJson);
              if (cachedKeys.size > 0) {
                const ttlSeconds = parseCacheMaxAgeSeconds(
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
        // Fall through to live JWKS fetch on edge-cache read error.
      } finally {
        clearTimeout(cacheTimer);
      }
    }

    const fetched = await fetchJwksFromNetwork(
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

export async function verifyFirebaseAuthRequest(
  request: Request,
  options: VerifyFirebaseAuthOptions = {}
): Promise<AuthVerificationResult> {
  const token = extractBearerToken(request);
  if (!token) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const segments = token.split(".");
  if (segments.length !== 3) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const [encodedHeader, encodedPayload, encodedSignature] = segments;
  if (
    !BASE64URL_SEGMENT_REGEX.test(encodedHeader) ||
    !BASE64URL_SEGMENT_REGEX.test(encodedPayload) ||
    !BASE64URL_SEGMENT_REGEX.test(encodedSignature)
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const header = decodeJsonSegment(encodedHeader);
  const payload = decodeJsonSegment(encodedPayload);
  const signatureBytes = decodeBase64UrlToBytes(encodedSignature);
  if (!header || !payload || !signatureBytes) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  if (header.alg !== "RS256") {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const kid = header.kid;
  if (
    typeof kid !== "string" ||
    kid.length === 0 ||
    kid.length > MAX_KID_LENGTH ||
    !PRINTABLE_ASCII_NO_SPACE_REGEX.test(kid)
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const nowMs = options.nowMs ?? Date.now();
  const nowSeconds = options.nowSeconds ?? Math.floor(nowMs / 1000);
  const state = options.jwksState ?? defaultJwksCacheState;
  const cooldownMs =
    options.unknownKidRefreshCooldownMs ?? DEFAULT_UNKNOWN_KID_REFRESH_COOLDOWN_MS;

  const initialLoad = await loadJwksKeys(state, nowMs, false, options);
  if (!initialLoad.ok) {
    return { ok: false, status: 503, error: "auth_service_unavailable" };
  }

  let verifyKey = initialLoad.keys.get(kid);
  if (!verifyKey) {
    if (nowMs - state.lastForcedRefreshAttemptMs < cooldownMs) {
      return { ok: false, status: 401, error: "unauthorized" };
    }
    state.lastForcedRefreshAttemptMs = nowMs;
    const refreshed = await loadJwksKeys(state, nowMs, true, options);
    if (!refreshed.ok) {
      return { ok: false, status: 503, error: "auth_service_unavailable" };
    }
    verifyKey = refreshed.keys.get(kid);
    if (!verifyKey) {
      return { ok: false, status: 401, error: "unauthorized" };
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
    return { ok: false, status: 401, error: "unauthorized" };
  }

  // Validate required Firebase ID Token claims
  if (payload.iss !== FIREBASE_EXPECTED_ISSUER) {
    return { ok: false, status: 401, error: "unauthorized" };
  }
  if (payload.aud !== FIREBASE_EXPECTED_AUDIENCE) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const exp = payload.exp;
  const iat = payload.iat;
  const authTime = payload.auth_time;

  if (typeof exp !== "number" || !Number.isFinite(exp) || exp <= nowSeconds) {
    return { ok: false, status: 401, error: "unauthorized" };
  }
  if (
    typeof iat !== "number" ||
    !Number.isFinite(iat) ||
    iat <= 0 ||
    iat > nowSeconds + MAX_CLOCK_SKEW_SECONDS ||
    iat > exp
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }
  if (
    typeof authTime !== "number" ||
    !Number.isFinite(authTime) ||
    authTime <= 0 ||
    authTime > nowSeconds + MAX_CLOCK_SKEW_SECONDS ||
    authTime > exp
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const sub = payload.sub;
  if (
    typeof sub !== "string" ||
    sub.length === 0 ||
    sub.length > MAX_UID_LENGTH ||
    sub.trim() !== sub
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  if (payload.email_verified !== true) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  const firebaseClaim = payload.firebase;
  if (
    !isPlainRecord(firebaseClaim) ||
    firebaseClaim.sign_in_provider !== "google.com"
  ) {
    return { ok: false, status: 401, error: "unauthorized" };
  }

  return {
    ok: true,
    context: {
      uid: sub,
      signInProvider: "google.com",
      emailVerified: true,
      issuedAt: iat,
      authTime,
      expiresAt: exp
    }
  };
}
