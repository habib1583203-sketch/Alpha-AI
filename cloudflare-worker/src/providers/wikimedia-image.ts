import type { ValidatedSearchPayload } from "../proxy-contract.ts";
import {
  DEFAULT_PROVIDER_TIMEOUT_MS,
  MAX_METADATA_TEXT_LENGTH,
  MAX_RESULT_TITLE_LENGTH,
  cancelResponseBodySafely,
  clampMaxResults,
  createTimeoutScope,
  fetchWithScope,
  isPlainRecord,
  isTimeoutError,
  parseRetryAfterSeconds,
  readBoundedJsonResponse,
  sanitizeHttpsUrl,
  sanitizePlainText,
  type NormalizedImageAttribution,
  type NormalizedImageResult,
  type NormalizedImageSearchResponse,
  type ProviderCallOptions,
  type ProviderCallResult
} from "./types.ts";

export const WIKIMEDIA_API_ENDPOINT = "https://commons.wikimedia.org/w/api.php";

const MAX_USER_AGENT_LENGTH = 256;
const MIN_USER_AGENT_LENGTH = 10;
const HEADER_CONTROL_CHARS_REGEX = /[\x00-\x1F\x7F]/;

// Only explicit server-side rejection / throttling MediaWiki search error codes qualify for refund.
// Removed `cantcreate` (account-creation error, unrelated to image search).
const REFUNDABLE_MEDIAWIKI_ERROR_CODES = new Set([
  "internal_api_error",
  "ratelimited",
  "readonly",
  "maxlag"
]);

// Strip known CirrusSearch/MediaWiki directive prefixes while preserving normal colons (e.g. "16:9").
const WIKIMEDIA_SEARCH_OPERATOR_REGEX =
  /(^|\s)-?(?:intitle|incategory|hastemplate|insource|prefix|filetype|filemime|filew|fileh|filesize|deepcat|linksto|morelike|boost-templates|prefer-recent|neartitle|subpageof):/gi;

export function sanitizeWikimediaQuery(rawQuery: string): string {
  return rawQuery
    .replace(WIKIMEDIA_SEARCH_OPERATOR_REGEX, "$1")
    .replace(/\s+/g, " ")
    .trim();
}

export function isValidWikimediaUserAgent(value: string | undefined): value is string {
  if (typeof value !== "string") {
    return false;
  }
  const trimmed = value.trim();
  return (
    trimmed.length >= MIN_USER_AGENT_LENGTH &&
    trimmed.length <= MAX_USER_AGENT_LENGTH &&
    !HEADER_CONTROL_CHARS_REGEX.test(trimmed)
  );
}

function isRefundableMediaWikiErrorCode(code: unknown): boolean {
  if (typeof code !== "string") {
    return false;
  }
  const normalized = code.trim().toLowerCase();
  return (
    REFUNDABLE_MEDIAWIKI_ERROR_CODES.has(normalized) ||
    normalized.startsWith("internal_api_error")
  );
}

function readExtMetadataField(
  extmetadata: Record<string, unknown> | null,
  field: string
): string | undefined {
  if (!extmetadata) {
    return undefined;
  }
  const entry = extmetadata[field];
  if (!isPlainRecord(entry) || typeof entry.value !== "string") {
    return undefined;
  }
  const cleaned = sanitizePlainText(entry.value, MAX_METADATA_TEXT_LENGTH);
  return cleaned || undefined;
}

function readExtMetadataUrl(
  extmetadata: Record<string, unknown> | null,
  field: string
): string | undefined {
  if (!extmetadata) {
    return undefined;
  }
  const entry = extmetadata[field];
  if (!isPlainRecord(entry)) {
    return undefined;
  }
  return sanitizeHttpsUrl(entry.value) ?? undefined;
}

function parseAttribution(
  extmetadata: Record<string, unknown> | null
): NormalizedImageAttribution {
  const author = readExtMetadataField(extmetadata, "Artist");
  const credit = readExtMetadataField(extmetadata, "Credit");
  const licenseShortName = readExtMetadataField(extmetadata, "LicenseShortName");
  const licenseUrl = readExtMetadataUrl(extmetadata, "LicenseUrl");
  const usageTerms = readExtMetadataField(extmetadata, "UsageTerms");
  const rawRequired = readExtMetadataField(extmetadata, "AttributionRequired");
  // Fail safe toward requiring attribution unless explicitly marked "false".
  const attributionRequired = rawRequired?.toLowerCase() !== "false";

  return {
    ...(author ? { author } : {}),
    ...(credit ? { credit } : {}),
    ...(licenseShortName ? { licenseShortName } : {}),
    ...(licenseUrl ? { licenseUrl } : {}),
    ...(usageTerms ? { usageTerms } : {}),
    attributionRequired
  };
}

function readPositiveDimension(value: unknown): number | undefined {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value <= 0) {
    return undefined;
  }
  return value;
}

function readSafeMimeType(value: unknown): string | undefined {
  if (typeof value !== "string") {
    return undefined;
  }
  const trimmed = value.trim().toLowerCase();
  return /^image\/[a-z0-9.+-]+$/.test(trimmed) ? trimmed : undefined;
}

/**
 * Wikimedia Commons MediaWiki Action API image search adapter.
 * - Fixed official HTTPS endpoint (never accepts client URLs).
 * - Requires a descriptive, server-configured User-Agent per Wikimedia policy.
 * - Single shared 8,000 ms timeout covers headers AND full response-body reading.
 * - Detects MediaWiki API errors via MediaWiki-API-Error header and JSON `error`/`errors`
 *   payloads even when HTTP status is 200 OK.
 * - Refund safety: refunds only on 429 or explicit server-side rejection codes
 *   (`internal_api_error`, `ratelimited`, `readonly`, `maxlag`). Ambiguous 500/502/503/504,
 *   timeouts, and client-triggered errors do NOT auto-refund.
 */
export async function searchWikimediaImages(
  payload: ValidatedSearchPayload,
  userAgent: string | undefined,
  options: ProviderCallOptions = {}
): Promise<ProviderCallResult<NormalizedImageSearchResponse>> {
  if (!isValidWikimediaUserAgent(userAgent)) {
    return {
      ok: false,
      reason: "unconfigured",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 501,
      clientError: "provider_not_configured"
    };
  }

  const sanitizedQuery = sanitizeWikimediaQuery(payload.query);
  if (!sanitizedQuery) {
    return {
      ok: false,
      reason: "client_error",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 502,
      clientError: "image_search_failed"
    };
  }

  const fetchFn = options.fetchFn ?? fetch;
  const timeoutMs = options.timeoutMs ?? DEFAULT_PROVIDER_TIMEOUT_MS;
  const limit = clampMaxResults(payload.maxResults, 5);
  const scope = createTimeoutScope(timeoutMs);
  let response: Response | undefined;

  const params = new URLSearchParams({
    action: "query",
    format: "json",
    formatversion: "2",
    generator: "search",
    gsrnamespace: "6",
    gsrlimit: String(limit),
    gsrsearch: sanitizedQuery,
    prop: "imageinfo",
    iiprop: "url|size|mime|extmetadata",
    iiurlwidth: "1024",
    errorformat: "plaintext"
  });

  try {
    try {
      response = await fetchWithScope(
        fetchFn,
        `${WIKIMEDIA_API_ENDPOINT}?${params.toString()}`,
        {
          method: "GET",
          headers: {
            Accept: "application/json",
            "User-Agent": userAgent.trim()
          }
        },
        scope
      );
    } catch (err) {
      if (scope.isTimedOut() || isTimeoutError(err)) {
        return {
          ok: false,
          reason: "timeout",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 504,
          clientError: "image_search_timeout"
        };
      }
      return {
        ok: false,
        reason: "network_error",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_unavailable"
      };
    }

    const retryAfterSeconds = parseRetryAfterSeconds(
      response.headers.get("Retry-After")
    );

    // MediaWiki emits this header on API-level errors even with HTTP 200 OK.
    const mediaWikiHeaderError = response.headers.get("MediaWiki-API-Error");
    if (mediaWikiHeaderError) {
      await cancelResponseBodySafely(response);
      return {
        ok: false,
        reason: "api_error",
        refundable: isRefundableMediaWikiErrorCode(mediaWikiHeaderError),
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_unavailable"
      };
    }

    if (!response.ok) {
      await cancelResponseBodySafely(response);
      switch (response.status) {
        case 429:
          return {
            ok: false,
            reason: "rate_limited",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "image_search_unavailable",
            ...(retryAfterSeconds ? { retryAfterSeconds } : {})
          };
        case 500:
        case 502:
        case 503:
          // Fail closed on ambiguous 500/502/503 responses.
          return {
            ok: false,
            reason: "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 502,
            clientError: "image_search_unavailable"
          };
        case 504:
          return {
            ok: false,
            reason: "timeout",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 504,
            clientError: "image_search_timeout"
          };
        default:
          return {
            ok: false,
            reason:
              response.status >= 400 && response.status < 500
                ? "client_error"
                : "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 502,
            clientError: "image_search_failed"
          };
      }
    }

    const parsed = await readBoundedJsonResponse(
      response,
      undefined,
      scope.signal
    );
    if (!parsed.ok) {
      if (parsed.reason === "timeout") {
        return {
          ok: false,
          reason: "timeout",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 504,
          clientError: "image_search_timeout"
        };
      }
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_invalid_response"
      };
    }

    if (!isPlainRecord(parsed.value)) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_invalid_response"
      };
    }

    // Critical MediaWiki quirk: API errors frequently arrive inside HTTP 200 JSON responses.
    const hasLegacyError =
      "error" in parsed.value &&
      parsed.value.error !== undefined &&
      parsed.value.error !== null;
    const hasModernErrors =
      Array.isArray(parsed.value.errors) && parsed.value.errors.length > 0;
    if (hasLegacyError || hasModernErrors) {
      const legacyRefundable =
        isPlainRecord(parsed.value.error) &&
        isRefundableMediaWikiErrorCode(parsed.value.error.code);
      const modernRefundable =
        hasModernErrors &&
        (parsed.value.errors as unknown[]).every(
          (entry) => isPlainRecord(entry) && isRefundableMediaWikiErrorCode(entry.code)
        );
      // Fail closed on mixed error/errors payloads: ALL present error structures must qualify.
      const refundable =
        (!hasLegacyError || legacyRefundable) &&
        (!hasModernErrors || modernRefundable);
      return {
        ok: false,
        reason: "api_error",
        refundable,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_unavailable"
      };
    }

    const hasQueryKey =
      "query" in parsed.value && parsed.value.query !== undefined;
    let pages: unknown[];
    if (!hasQueryKey) {
      // MediaWiki legitimately omits `query` on zero-result responses when `batchcomplete: true`.
      if (parsed.value.batchcomplete !== true) {
        return {
          ok: false,
          reason: "invalid_response",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 502,
          clientError: "image_search_invalid_response"
        };
      }
      pages = [];
    } else if (!isPlainRecord(parsed.value.query)) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_invalid_response"
      };
    } else if (parsed.value.query.pages === undefined) {
      if (parsed.value.batchcomplete !== true) {
        return {
          ok: false,
          reason: "invalid_response",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 502,
          clientError: "image_search_invalid_response"
        };
      }
      pages = [];
    } else if (!Array.isArray(parsed.value.query.pages)) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_search_invalid_response"
      };
    } else {
      pages = parsed.value.query.pages;
    }

    const normalized: NormalizedImageResult[] = [];
    for (const rawPage of pages) {
      if (normalized.length >= limit) {
        break;
      }
      if (!isPlainRecord(rawPage) || !Array.isArray(rawPage.imageinfo)) {
        continue;
      }
      const info = rawPage.imageinfo[0];
      if (!isPlainRecord(info)) {
        continue;
      }

      const imageUrl =
        sanitizeHttpsUrl(info.thumburl) ?? sanitizeHttpsUrl(info.url);
      const pageUrl = sanitizeHttpsUrl(info.descriptionurl);
      if (!imageUrl || !pageUrl) {
        continue;
      }

      const rawTitle =
        typeof rawPage.title === "string"
          ? rawPage.title.replace(/^File:/i, "")
          : "";
      const title =
        sanitizePlainText(rawTitle, MAX_RESULT_TITLE_LENGTH) ||
        "Wikimedia Commons image";
      const extmetadata = isPlainRecord(info.extmetadata) ? info.extmetadata : null;
      const width =
        readPositiveDimension(info.thumbwidth) ?? readPositiveDimension(info.width);
      const height =
        readPositiveDimension(info.thumbheight) ?? readPositiveDimension(info.height);
      const mimeType = readSafeMimeType(info.mime);

      normalized.push({
        title,
        imageUrl,
        pageUrl,
        ...(width !== undefined ? { width } : {}),
        ...(height !== undefined ? { height } : {}),
        ...(mimeType ? { mimeType } : {}),
        attribution: parseAttribution(extmetadata)
      });
    }

    return {
      ok: true,
      data: {
        provider: "wikimedia",
        results: normalized
      }
    };
  } finally {
    scope.dispose();
  }
}
