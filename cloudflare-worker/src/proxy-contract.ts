import type { QuotaEndpointKey } from "./user-quota-do.ts";

export const MAX_SEARCH_QUERY_LENGTH = 500;
export const MAX_SEARCH_RESULTS = 10;
export const MAX_IMAGE_PROMPT_LENGTH = 1000;

export const ALLOWED_IMAGE_ASPECT_RATIOS = [
  "1:1",
  "16:9",
  "9:16",
  "4:3",
  "3:4"
] as const;

export type ImageAspectRatio = (typeof ALLOWED_IMAGE_ASPECT_RATIOS)[number];

const ALLOWED_SEARCH_KEYS = new Set(["query", "maxResults"]);
const ALLOWED_IMAGE_KEYS = new Set(["prompt", "aspectRatio"]);
const ALLOWED_ASPECT_RATIO_SET = new Set<string>(ALLOWED_IMAGE_ASPECT_RATIOS);
// Disallow ASCII control characters (except no newlines in search query; allow clean text checks)
const DISALLOWED_CONTROL_CHARS_REGEX = /[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/;

export interface ValidatedSearchPayload {
  readonly query: string;
  readonly maxResults?: number;
}

export interface ValidatedImagePayload {
  readonly prompt: string;
  readonly aspectRatio?: ImageAspectRatio;
}

export type ValidatedProxyPayload =
  | { readonly ok: true; readonly endpoint: "search"; readonly payload: ValidatedSearchPayload }
  | { readonly ok: true; readonly endpoint: "image"; readonly payload: ValidatedImagePayload }
  | { readonly ok: false; readonly status: 400; readonly error: "invalid_request" };

function toBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.byteLength; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

/**
 * Generates an opaque, unpredictable server-side debit identifier (192 bits of CSPRNG entropy).
 * Never derives from UID, timestamp, IP, or client-supplied input.
 */
export function generateServerDebitId(): string {
  const randomBytes = new Uint8Array(24);
  crypto.getRandomValues(randomBytes);
  return `dbt_${toBase64Url(randomBytes)}`;
}

function hasOnlyAllowedKeys(
  record: Record<string, unknown>,
  allowedKeys: ReadonlySet<string>
): boolean {
  // Use getOwnPropertyNames so own "__proto__" keys from JSON.parse are always caught.
  const keys = Object.getOwnPropertyNames(record);
  for (const key of keys) {
    if (!allowedKeys.has(key)) {
      return false;
    }
  }
  return true;
}

/**
 * Strictly validates and extracts only explicitly allowlisted fields from a parsed JSON object.
 * Rejects any unexpected field (including client-supplied uid, ip, quota, debitId, endpoint,
 * __proto__, constructor, prototype), invalid types, control characters, and oversized strings.
 */
export function validateProxyPayload(
  endpoint: QuotaEndpointKey,
  rawBody: Record<string, unknown>
): ValidatedProxyPayload {
  if (endpoint === "search") {
    if (!hasOnlyAllowedKeys(rawBody, ALLOWED_SEARCH_KEYS)) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    if (typeof rawBody.query !== "string") {
      return { ok: false, status: 400, error: "invalid_request" };
    }
    const query = rawBody.query.trim();
    if (
      query.length === 0 ||
      query.length > MAX_SEARCH_QUERY_LENGTH ||
      DISALLOWED_CONTROL_CHARS_REGEX.test(query)
    ) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    let maxResults: number | undefined;
    if (rawBody.maxResults !== undefined) {
      if (
        typeof rawBody.maxResults !== "number" ||
        !Number.isSafeInteger(rawBody.maxResults) ||
        rawBody.maxResults < 1 ||
        rawBody.maxResults > MAX_SEARCH_RESULTS
      ) {
        return { ok: false, status: 400, error: "invalid_request" };
      }
      maxResults = rawBody.maxResults;
    }

    return {
      ok: true,
      endpoint: "search",
      payload: maxResults !== undefined ? { query, maxResults } : { query }
    };
  }

  if (endpoint === "image") {
    if (!hasOnlyAllowedKeys(rawBody, ALLOWED_IMAGE_KEYS)) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    if (typeof rawBody.prompt !== "string") {
      return { ok: false, status: 400, error: "invalid_request" };
    }
    const prompt = rawBody.prompt.trim();
    if (
      prompt.length === 0 ||
      prompt.length > MAX_IMAGE_PROMPT_LENGTH ||
      DISALLOWED_CONTROL_CHARS_REGEX.test(prompt)
    ) {
      return { ok: false, status: 400, error: "invalid_request" };
    }

    let aspectRatio: ImageAspectRatio | undefined;
    if (rawBody.aspectRatio !== undefined) {
      if (
        typeof rawBody.aspectRatio !== "string" ||
        !ALLOWED_ASPECT_RATIO_SET.has(rawBody.aspectRatio)
      ) {
        return { ok: false, status: 400, error: "invalid_request" };
      }
      aspectRatio = rawBody.aspectRatio as ImageAspectRatio;
    }

    return {
      ok: true,
      endpoint: "image",
      payload: aspectRatio !== undefined ? { prompt, aspectRatio } : { prompt }
    };
  }

  return { ok: false, status: 400, error: "invalid_request" };
}
