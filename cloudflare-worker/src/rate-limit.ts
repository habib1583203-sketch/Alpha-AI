import {
  DEFAULT_STREAM_CANCEL_TIMEOUT_MS,
  cancelWithTimeout,
  raceWithAbort
} from "./bounded-stream.ts";

export const MAX_PROXY_BODY_BYTES = 8192; // Strict 8 KB limit
export const DEFAULT_REQUEST_BODY_TIMEOUT_MS = 5_000;
export const BURST_RETRY_AFTER_SECONDS = "60";

const MIN_REQUEST_BODY_TIMEOUT_MS = 10;
const MAX_REQUEST_BODY_TIMEOUT_MS = 15_000;
const MAX_IP_HEADER_LENGTH = 64;
// Conservative IPv4 / IPv6 character allowlist (blocks arbitrary log-injection / non-IP strings)
const VALID_CLIENT_IP_REGEX = /^[0-9a-fA-F:.]+$/;

export interface RateLimitBinding {
  limit(options: { readonly key: string }): Promise<{ readonly success: boolean }>;
}

export interface RequestGuardConfig {
  readonly allowedOrigins?: readonly string[];
  readonly maxBodyBytes?: number;
  readonly bodyReadTimeoutMs?: number;
}

export type RequestGuardResult =
  | {
      readonly ok: true;
      readonly body: Record<string, unknown>;
    }
  | {
      readonly ok: false;
      readonly status: 400 | 403 | 405 | 408 | 413 | 415;
      readonly error: string;
      readonly extraHeaders?: Record<string, string>;
    };

export type RateLimitCheckResult =
  | { readonly ok: true }
  | {
      readonly ok: false;
      readonly status: 403 | 429 | 503;
      readonly error: string;
      readonly extraHeaders?: Record<string, string>;
    };

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function isAbortLikeError(err: unknown): boolean {
  if (!err || typeof err !== "object") {
    return false;
  }
  const name = (err as { name?: unknown }).name;
  return name === "AbortError" || name === "TimeoutError";
}

function resolveMaxProxyBodyBytes(rawMaxBytes: number | undefined): number {
  if (
    typeof rawMaxBytes !== "number" ||
    !Number.isFinite(rawMaxBytes) ||
    rawMaxBytes <= 0
  ) {
    return MAX_PROXY_BODY_BYTES;
  }
  return Math.min(Math.max(1, Math.floor(rawMaxBytes)), MAX_PROXY_BODY_BYTES);
}

function resolveRequestBodyTimeoutMs(rawTimeoutMs: number | undefined): number {
  if (
    typeof rawTimeoutMs !== "number" ||
    !Number.isFinite(rawTimeoutMs) ||
    rawTimeoutMs <= 0
  ) {
    return DEFAULT_REQUEST_BODY_TIMEOUT_MS;
  }
  return Math.min(
    Math.max(MIN_REQUEST_BODY_TIMEOUT_MS, rawTimeoutMs),
    MAX_REQUEST_BODY_TIMEOUT_MS
  );
}

function parseMediaType(contentTypeHeader: string | null): string | null {
  if (!contentTypeHeader) {
    return null;
  }
  const semiIndex = contentTypeHeader.indexOf(";");
  const mediaType = (
    semiIndex >= 0 ? contentTypeHeader.slice(0, semiIndex) : contentTypeHeader
  )
    .trim()
    .toLowerCase();
  return mediaType || null;
}

function parsePositiveStrictInt(raw: string): number | null {
  const trimmed = raw.trim();
  if (!/^\d+$/.test(trimmed)) {
    return null;
  }
  const value = Number.parseInt(trimmed, 10);
  return Number.isSafeInteger(value) ? value : null;
}

async function readStreamWithinLimit(
  request: Request,
  maxBytes: number,
  bodyReadTimeoutMs: number
): Promise<
  | { readonly ok: true; readonly bytes: Uint8Array }
  | { readonly ok: false; readonly status: 400 | 408 | 413; readonly error: string }
> {
  const bodyStream = request.body;
  if (!bodyStream) {
    return { ok: false, status: 400, error: "invalid_json" };
  }

  const reader = bodyStream.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;
  const controller = new AbortController();
  const timeoutMs = resolveRequestBodyTimeoutMs(bodyReadTimeoutMs);
  const timer = setTimeout(() => {
    controller.abort(new DOMException("Request body timed out", "TimeoutError"));
  }, timeoutMs);

  try {
    while (true) {
      if (controller.signal.aborted) {
        await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
        return { ok: false, status: 408, error: "request_timeout" };
      }

      const step = await raceWithAbort(reader.read(), controller.signal);
      if (step.aborted) {
        await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
        return { ok: false, status: 408, error: "request_timeout" };
      }

      const { done, value } = step.value;
      if (done) {
        break;
      }
      if (!value || value.byteLength === 0) {
        continue;
      }
      totalBytes += value.byteLength;
      if (totalBytes > maxBytes) {
        await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
        return { ok: false, status: 413, error: "payload_too_large" };
      }
      chunks.push(value);
    }
  } catch (err) {
    await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
    if (controller.signal.aborted || isAbortLikeError(err)) {
      return { ok: false, status: 408, error: "request_timeout" };
    }
    return { ok: false, status: 400, error: "invalid_json" };
  } finally {
    clearTimeout(timer);
    try {
      reader.releaseLock();
    } catch {
      // Ignore already-released reader locks
    }
  }

  if (totalBytes === 0) {
    return { ok: false, status: 400, error: "invalid_json" };
  }

  const merged = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { ok: true, bytes: merged };
}

/**
 * Enforces method, Origin allowlist, Content-Type, Content-Length, streamed body cap (8 KB),
 * bounded wall-clock body read timeout, and UTF-8 JSON object parsing before any auth
 * cryptography executes.
 */
export async function validateProtectedProxyRequest(
  request: Request,
  config: RequestGuardConfig = {}
): Promise<RequestGuardResult> {
  if (request.method !== "POST") {
    return {
      ok: false,
      status: 405,
      error: "method_not_allowed",
      extraHeaders: { Allow: "POST" }
    };
  }

  const originHeader = request.headers.get("Origin");
  if (originHeader !== null) {
    const trimmedOrigin = originHeader.trim();
    const allowlist = config.allowedOrigins ?? [];
    if (!trimmedOrigin || !allowlist.includes(trimmedOrigin)) {
      return {
        ok: false,
        status: 403,
        error: "origin_not_allowed"
      };
    }
  }

  const mediaType = parseMediaType(request.headers.get("Content-Type"));
  if (mediaType !== "application/json") {
    return {
      ok: false,
      status: 415,
      error: "unsupported_media_type"
    };
  }

  const maxBytes = resolveMaxProxyBodyBytes(config.maxBodyBytes);
  const contentLengthRaw = request.headers.get("Content-Length");
  if (contentLengthRaw !== null) {
    const declaredLength = parsePositiveStrictInt(contentLengthRaw);
    if (declaredLength === null) {
      return { ok: false, status: 400, error: "invalid_content_length" };
    }
    if (declaredLength > maxBytes) {
      return { ok: false, status: 413, error: "payload_too_large" };
    }
  }

  const bodyReadTimeoutMs = resolveRequestBodyTimeoutMs(config.bodyReadTimeoutMs);
  const readResult = await readStreamWithinLimit(request, maxBytes, bodyReadTimeoutMs);
  if (!readResult.ok) {
    return readResult;
  }

  let parsed: unknown;
  try {
    const jsonText = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(
      readResult.bytes
    );
    parsed = JSON.parse(jsonText);
  } catch {
    return { ok: false, status: 400, error: "invalid_json" };
  }

  if (!isPlainRecord(parsed)) {
    return { ok: false, status: 400, error: "invalid_json" };
  }

  return { ok: true, body: parsed };
}

/**
 * Extracts client IP strictly from Cloudflare's edge-injected CF-Connecting-IP header.
 * Never reads X-Forwarded-For, query parameters, or JSON fields.
 */
export function extractTrustedClientIp(request: Request): string | null {
  const rawIp = request.headers.get("CF-Connecting-IP");
  if (!rawIp) {
    return null;
  }
  const trimmed = rawIp.trim();
  if (
    !trimmed ||
    trimmed.length > MAX_IP_HEADER_LENGTH ||
    !VALID_CLIENT_IP_REGEX.test(trimmed)
  ) {
    return null;
  }
  return trimmed;
}

/**
 * Pre-authentication IP burst guard. Fails closed if CF-Connecting-IP or binding is missing/errors.
 */
export async function enforceIpBurstLimit(
  request: Request,
  limiter: RateLimitBinding | undefined
): Promise<RateLimitCheckResult> {
  const clientIp = extractTrustedClientIp(request);
  if (!clientIp) {
    return {
      ok: false,
      status: 403,
      error: "client_identity_unavailable"
    };
  }

  if (!limiter || typeof limiter.limit !== "function") {
    return {
      ok: false,
      status: 503,
      error: "rate_limit_unavailable"
    };
  }

  try {
    const outcome = await limiter.limit({ key: `ip:${clientIp}` });
    if (!outcome || outcome.success !== true) {
      return {
        ok: false,
        status: 429,
        error: "rate_limit_exceeded",
        extraHeaders: { "Retry-After": BURST_RETRY_AFTER_SECONDS }
      };
    }
    return { ok: true };
  } catch {
    return {
      ok: false,
      status: 503,
      error: "rate_limit_unavailable"
    };
  }
}

/**
 * Post-authentication UID burst guard using strictly the verified Firebase UID.
 */
export async function enforceUidBurstLimit(
  verifiedUid: string,
  limiter: RateLimitBinding | undefined
): Promise<RateLimitCheckResult> {
  if (!verifiedUid || verifiedUid.trim() !== verifiedUid) {
    return {
      ok: false,
      status: 403,
      error: "forbidden"
    };
  }

  if (!limiter || typeof limiter.limit !== "function") {
    return {
      ok: false,
      status: 503,
      error: "rate_limit_unavailable"
    };
  }

  try {
    const outcome = await limiter.limit({ key: `uid:${verifiedUid}` });
    if (!outcome || outcome.success !== true) {
      return {
        ok: false,
        status: 429,
        error: "rate_limit_exceeded",
        extraHeaders: { "Retry-After": BURST_RETRY_AFTER_SECONDS }
      };
    }
    return { ok: true };
  } catch {
    return {
      ok: false,
      status: 503,
      error: "rate_limit_unavailable"
    };
  }
}
