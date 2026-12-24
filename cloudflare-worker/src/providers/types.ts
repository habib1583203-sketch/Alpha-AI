import {
  DEFAULT_STREAM_CANCEL_TIMEOUT_MS,
  cancelWithTimeout,
  readBoundedTextResponse
} from "../bounded-stream.ts";

export { DEFAULT_STREAM_CANCEL_TIMEOUT_MS };

export type SearchProviderName = "exa" | "tavily";
export type ImageSearchProviderName = "wikimedia";
export type ImageGenerationProviderName = "cloudflare-workers-ai";

export interface NormalizedSearchResult {
  readonly title: string;
  readonly url: string;
  readonly snippet: string;
  readonly publishedDate?: string;
}

export interface NormalizedSearchResponse {
  readonly provider: SearchProviderName;
  readonly results: readonly NormalizedSearchResult[];
  readonly fallbackUsed: boolean;
}

export interface NormalizedImageGenerationResponse {
  readonly provider: ImageGenerationProviderName;
  readonly model: string;
  readonly mimeType: "image/jpeg" | "image/png" | "image/webp";
  readonly imageBase64: string;
}

export interface NormalizedImageAttribution {
  readonly author?: string;
  readonly credit?: string;
  readonly licenseShortName?: string;
  readonly licenseUrl?: string;
  readonly usageTerms?: string;
  readonly attributionRequired: boolean;
}

export interface NormalizedImageResult {
  readonly title: string;
  readonly imageUrl: string;
  readonly pageUrl: string;
  readonly width?: number;
  readonly height?: number;
  readonly mimeType?: string;
  readonly attribution: NormalizedImageAttribution;
}

export interface NormalizedImageSearchResponse {
  readonly provider: ImageSearchProviderName;
  readonly results: readonly NormalizedImageResult[];
}

export type ProviderFailureReason =
  | "unconfigured"
  | "auth_error"
  | "quota_exhausted"
  | "rate_limited"
  | "service_overloaded"
  | "server_error"
  | "api_error"
  | "client_error"
  | "invalid_response"
  | "timeout"
  | "network_error";

export type ProviderCallResult<T> =
  | {
      readonly ok: true;
      readonly data: T;
    }
  | {
      readonly ok: false;
      readonly reason: ProviderFailureReason;
      readonly refundable: boolean;
      readonly fallbackEligible: boolean;
      readonly clientStatus: 501 | 502 | 503 | 504;
      readonly clientError: string;
      readonly retryAfterSeconds?: string;
    };

export interface ProviderCallOptions {
  readonly fetchFn?: typeof fetch;
  readonly timeoutMs?: number;
}

export const DEFAULT_PROVIDER_TIMEOUT_MS = 8_000;
export const MAX_UPSTREAM_RESPONSE_BYTES = 262_144; // 256 KB
export const MAX_RESULT_TITLE_LENGTH = 200;
export const MAX_RESULT_SNIPPET_LENGTH = 600;
export const MAX_METADATA_TEXT_LENGTH = 240;

const CONTROL_CHARS_REGEX = /[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/;
const CONTROL_CHARS_GLOBAL_REGEX = /[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/g;
const SCRIPT_STYLE_BLOCK_REGEX = /<(script|style)\b[^>]*>[\s\S]*?<\/\1\s*>/gi;
const HTML_TAG_REGEX = /<[^>]*>/g;
const WHITESPACE_COLLAPSE_REGEX = /\s+/g;
const ISO_DATE_PREFIX_REGEX = /^\d{4}-\d{2}-\d{2}/;
const IPV4_LITERAL_REGEX = /^\d{1,3}(?:\.\d{1,3}){3}$/;

export function isPlainRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function isNonEmptySecret(value: string | undefined): value is string {
  return typeof value === "string" && value.trim().length > 0;
}

export function clampMaxResults(value: number | undefined, defaultCount = 5): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value)) {
    return defaultCount;
  }
  return Math.min(Math.max(1, value), 10);
}

/**
 * Validates that an upstream-supplied URL is strictly HTTPS on the default port (443),
 * without embedded credentials, control characters, localhost, or IP literal hosts.
 * Rejects http:, javascript:, data:, file:, non-default ports, and IP literals.
 */
export function sanitizeHttpsUrl(raw: unknown): string | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (!trimmed || trimmed.length > 2048 || CONTROL_CHARS_REGEX.test(trimmed)) {
    return null;
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return null;
  }
  if (parsed.protocol !== "https:") {
    return null;
  }
  if (parsed.username || parsed.password) {
    return null;
  }
  if (parsed.port !== "" && parsed.port !== "443") {
    return null;
  }
  const host = parsed.hostname.toLowerCase();
  if (
    !host ||
    host.endsWith(".") ||
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host.endsWith(".local") ||
    host.startsWith("[") ||
    host.endsWith("]") ||
    host.includes(":") ||
    IPV4_LITERAL_REGEX.test(host)
  ) {
    return null;
  }
  return parsed.toString();
}

function decodeMinimalHtmlEntities(input: string): string {
  return input
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .replace(/&nbsp;/gi, " ");
}

/**
 * Strips HTML markup (including script/style blocks and entity-encoded / nested markup),
 * removes control characters and stray angle brackets, collapses whitespace, and enforces
 * a strict max length so decoded entities can never reintroduce markup.
 */
export function sanitizePlainText(raw: unknown, maxLength: number): string {
  if (typeof raw !== "string") {
    return "";
  }
  let current = raw;
  for (let pass = 0; pass < 3; pass++) {
    const stripped = current
      .replace(SCRIPT_STYLE_BLOCK_REGEX, " ")
      .replace(HTML_TAG_REGEX, " ");
    const decoded = decodeMinimalHtmlEntities(stripped);
    if (decoded === current) {
      break;
    }
    current = decoded;
  }
  const cleaned = current
    .replace(SCRIPT_STYLE_BLOCK_REGEX, " ")
    .replace(HTML_TAG_REGEX, " ")
    .replace(/[<>]/g, "")
    .replace(CONTROL_CHARS_GLOBAL_REGEX, "")
    .replace(WHITESPACE_COLLAPSE_REGEX, " ")
    .trim();
  if (cleaned.length <= maxLength) {
    return cleaned;
  }
  return `${cleaned.slice(0, Math.max(0, maxLength - 3)).trimEnd()}...`;
}

export function sanitizeIsoDate(raw: unknown): string | undefined {
  if (typeof raw !== "string") {
    return undefined;
  }
  const trimmed = raw.trim();
  if (!ISO_DATE_PREFIX_REGEX.test(trimmed)) {
    return undefined;
  }
  const datePart = trimmed.slice(0, 10);
  const parsed = new Date(`${datePart}T00:00:00.000Z`);
  if (Number.isNaN(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== datePart) {
    return undefined;
  }
  return datePart;
}

export function parseRetryAfterSeconds(raw: string | null): string | undefined {
  if (!raw) {
    return undefined;
  }
  const trimmed = raw.trim();
  if (!/^\d+$/.test(trimmed)) {
    return undefined;
  }
  const seconds = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(seconds) || seconds <= 0) {
    return undefined;
  }
  return String(Math.min(seconds, 86_400));
}

export function isTimeoutError(err: unknown): boolean {
  if (!err || typeof err !== "object") {
    return false;
  }
  const name = (err as { name?: unknown }).name;
  return name === "AbortError" || name === "TimeoutError";
}

export interface TimeoutScope {
  readonly signal: AbortSignal;
  readonly isTimedOut: () => boolean;
  readonly dispose: () => void;
}

/**
 * Creates a single AbortController timeout scope shared across BOTH fetch() headers
 * AND full response-body reading/cancellation. Always call dispose() in finally.
 * Non-finite (NaN, Infinity, -Infinity) or non-positive values fall back safely to
 * DEFAULT_PROVIDER_TIMEOUT_MS so timeout deadlines can never silently become ineffective.
 */
export function createTimeoutScope(timeoutMs: number): TimeoutScope {
  const controller = new AbortController();
  const safeMs =
    typeof timeoutMs === "number" && Number.isFinite(timeoutMs) && timeoutMs > 0
      ? timeoutMs
      : DEFAULT_PROVIDER_TIMEOUT_MS;
  const clampedMs = Math.min(Math.max(50, safeMs), 30_000);
  let timedOut = false;

  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort(new DOMException("Upstream request timed out", "TimeoutError"));
  }, clampedMs);

  return {
    signal: controller.signal,
    isTimedOut: () => timedOut || controller.signal.aborted,
    dispose: () => {
      clearTimeout(timer);
    }
  };
}

/**
 * Executes fetch against a fixed HTTPS endpoint bound to an active TimeoutScope
 * with redirect: "error" to prevent redirect-based SSRF.
 * The caller MUST keep scope active until the response body is fully read or cancelled.
 */
export async function fetchWithScope(
  fetchFn: typeof fetch,
  url: string,
  init: RequestInit,
  scope: TimeoutScope
): Promise<Response> {
  if (scope.signal.aborted) {
    throw scope.signal.reason ?? new DOMException("Upstream request timed out", "TimeoutError");
  }
  return await fetchFn(url, {
    ...init,
    redirect: "error",
    signal: scope.signal
  });
}

export async function cancelResponseBodySafely(
  response: Response | undefined,
  cancelTimeoutMs = DEFAULT_STREAM_CANCEL_TIMEOUT_MS
): Promise<void> {
  const body = response?.body;
  if (!body) {
    return;
  }
  await cancelWithTimeout(() => body.cancel(), cancelTimeoutMs);
}

export type BoundedJsonReadResult =
  | { readonly ok: true; readonly value: unknown }
  | { readonly ok: false; readonly reason: "timeout" | "too_large" | "invalid_json" | "stream_error" };

/**
 * Reads an upstream JSON response body with:
 * - Content-Length precheck on BOTH bodyless and streamed responses
 * - Strict byte ceiling (256 KB default)
 * - Active AbortSignal enforcement on every read operation
 * - Bounded stream cancellation on abort, oversize, or read error
 */
export async function readBoundedJsonResponse(
  response: Response,
  maxBytes = MAX_UPSTREAM_RESPONSE_BYTES,
  signal?: AbortSignal,
  cancelTimeoutMs = DEFAULT_STREAM_CANCEL_TIMEOUT_MS
): Promise<BoundedJsonReadResult> {
  const textResult = await readBoundedTextResponse(
    response,
    maxBytes,
    signal,
    cancelTimeoutMs
  );
  if (!textResult.ok) {
    return textResult;
  }
  if (textResult.text.length === 0) {
    return { ok: false, reason: "invalid_json" };
  }
  try {
    return { ok: true, value: JSON.parse(textResult.text) };
  } catch {
    return { ok: false, reason: "invalid_json" };
  }
}
