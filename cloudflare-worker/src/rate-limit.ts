import {
  DEFAULT_STREAM_CANCEL_TIMEOUT_MS,
  cancelWithTimeout
} from "./bounded-stream.ts";

export const MAX_PROXY_BODY_BYTES = 8192; // Strict 8 KB limit
export const BURST_RETRY_AFTER_SECONDS = "60";

const MAX_IP_HEADER_LENGTH = 64;
// Conservative IPv4 / IPv6 character allowlist (blocks arbitrary log-injection / non-IP strings)
const VALID_CLIENT_IP_REGEX = /^[0-9a-fA-F:.]+$/;

export interface RateLimitBinding {
  limit(options: { readonly key: string }): Promise<{ readonly success: boolean }>;
}

export interface RequestGuardConfig {
  readonly allowedOrigins?: readonly string[];
  readonly maxBodyBytes?: number;
}

export type RequestGuardResult =
  | {
      readonly ok: true;
      readonly body: Record<string, unknown>;
    }
  | {
      readonly ok: false;
      readonly status: 400 | 403 | 405 | 413 | 415;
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
  maxBytes: number
): Promise<{ readonly ok: true; readonly bytes: Uint8Array } | { readonly ok: false; readonly status: 400 | 413; readonly error: string }> {
  const bodyStream = request.body;
  if (!bodyStream) {
    return { ok: false, status: 400, error: "invalid_json" };
  }

  const reader = bodyStream.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;

  try {
    while (true) {
      const { done, value } = await reader.read();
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
  } catch {
    await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
    return { ok: false, status: 400, error: "invalid_json" };
  } finally {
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
 * and UTF-8 JSON object parsing before any auth cryptography executes.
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

  const maxBytes = config.maxBodyBytes ?? MAX_PROXY_BODY_BYTES;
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

  const readResult = await readStreamWithinLimit(request, maxBytes);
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
