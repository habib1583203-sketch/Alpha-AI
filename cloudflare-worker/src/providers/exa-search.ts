import type { ValidatedSearchPayload } from "../proxy-contract.ts";
import {
  DEFAULT_PROVIDER_TIMEOUT_MS,
  MAX_RESULT_SNIPPET_LENGTH,
  MAX_RESULT_TITLE_LENGTH,
  cancelResponseBodySafely,
  clampMaxResults,
  createTimeoutScope,
  fetchWithScope,
  isNonEmptySecret,
  isPlainRecord,
  isTimeoutError,
  parseRetryAfterSeconds,
  readBoundedJsonResponse,
  sanitizeHttpsUrl,
  sanitizeIsoDate,
  sanitizePlainText,
  type NormalizedSearchResponse,
  type NormalizedSearchResult,
  type ProviderCallOptions,
  type ProviderCallResult
} from "./types.ts";

export const EXA_SEARCH_ENDPOINT = "https://api.exa.ai/search";
export const EXA_SEARCH_MODE = "lite" as const;

const MAX_EXA_ERROR_BODY_BYTES = 16_384; // 16 KB cap for verifying 503 SERVICE_OVERLOADED

function extractExaSnippet(item: Record<string, unknown>): string {
  if (typeof item.text === "string" && item.text.trim()) {
    return sanitizePlainText(item.text, MAX_RESULT_SNIPPET_LENGTH);
  }
  if (Array.isArray(item.highlights)) {
    const joined = item.highlights
      .filter((h): h is string => typeof h === "string" && h.trim().length > 0)
      .slice(0, 2)
      .join(" ");
    if (joined) {
      return sanitizePlainText(joined, MAX_RESULT_SNIPPET_LENGTH);
    }
  }
  if (typeof item.summary === "string" && item.summary.trim()) {
    return sanitizePlainText(item.summary, MAX_RESULT_SNIPPET_LENGTH);
  }
  return "";
}

function isConfirmedExaServiceOverloaded(body: unknown): boolean {
  if (!isPlainRecord(body)) {
    return false;
  }
  const fields = [body.tag, body.code, body.error];
  for (const field of fields) {
    if (typeof field === "string" && field.trim().toUpperCase() === "SERVICE_OVERLOADED") {
      return true;
    }
  }
  return false;
}

/**
 * Exa AI Search adapter (primary web search provider).
 * - Fixed official HTTPS endpoint (never accepts client URLs).
 * - Uses server-side EXA_API_KEY exclusively via x-api-key header.
 * - Uses Lite search mode to maximize free-tier sustainability.
 * - Single shared 8,000 ms timeout covers headers AND full response-body reading.
 * - Provider-specific refund safety:
 *   - 401/403 (auth rejected), 402 (credits exhausted), 429 (rate limited): refundable & fallback-eligible.
 *   - 503 ONLY when body explicitly confirms `SERVICE_OVERLOADED`: refundable & fallback-eligible.
 *   - Generic/unverified 503, 500, 502, 504, timeouts, thrown network errors, 4xx, invalid JSON:
 *     NON-refundable & NON-fallback (fail closed; no speculative billing assumptions).
 * - Zero internal retries.
 */
export async function searchWithExa(
  payload: ValidatedSearchPayload,
  apiKey: string | undefined,
  options: ProviderCallOptions = {}
): Promise<ProviderCallResult<NormalizedSearchResponse>> {
  if (!isNonEmptySecret(apiKey)) {
    return {
      ok: false,
      reason: "unconfigured",
      refundable: false,
      fallbackEligible: true,
      clientStatus: 501,
      clientError: "provider_not_configured"
    };
  }

  const fetchFn = options.fetchFn ?? fetch;
  const timeoutMs = options.timeoutMs ?? DEFAULT_PROVIDER_TIMEOUT_MS;
  const numResults = clampMaxResults(payload.maxResults, 5);
  const scope = createTimeoutScope(timeoutMs);
  let response: Response | undefined;

  try {
    try {
      response = await fetchWithScope(
        fetchFn,
        EXA_SEARCH_ENDPOINT,
        {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "x-api-key": apiKey.trim()
          },
          body: JSON.stringify({
            query: payload.query,
            type: EXA_SEARCH_MODE,
            numResults,
            contents: {
              text: { maxCharacters: MAX_RESULT_SNIPPET_LENGTH }
            }
          })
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
          clientError: "search_timeout"
        };
      }
      // Ambiguous thrown fetch error (may occur after bytes reached origin) — fail closed.
      return {
        ok: false,
        reason: "network_error",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "search_unavailable"
      };
    }

    const retryAfterSeconds = parseRetryAfterSeconds(
      response.headers.get("Retry-After")
    );

    if (!response.ok) {
      switch (response.status) {
        case 401:
        case 403:
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason: "auth_error",
            refundable: true,
            fallbackEligible: true,
            clientStatus: 503,
            clientError: "search_unavailable"
          };
        case 402:
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason: "quota_exhausted",
            refundable: true,
            fallbackEligible: true,
            clientStatus: 503,
            clientError: "search_unavailable"
          };
        case 429:
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason: "rate_limited",
            refundable: true,
            fallbackEligible: true,
            clientStatus: 503,
            clientError: "search_unavailable",
            ...(retryAfterSeconds ? { retryAfterSeconds } : {})
          };
        case 503: {
          // Exa explicitly documents SERVICE_OVERLOADED as non-billing.
          // Unverified/generic 503 (e.g. CDN/proxy) fails closed without refund.
          const errBody = await readBoundedJsonResponse(
            response,
            MAX_EXA_ERROR_BODY_BYTES,
            scope.signal
          );
          if (!errBody.ok && errBody.reason === "timeout") {
            return {
              ok: false,
              reason: "timeout",
              refundable: false,
              fallbackEligible: false,
              clientStatus: 504,
              clientError: "search_timeout"
            };
          }
          if (errBody.ok && isConfirmedExaServiceOverloaded(errBody.value)) {
            return {
              ok: false,
              reason: "service_overloaded",
              refundable: true,
              fallbackEligible: true,
              clientStatus: 503,
              clientError: "search_unavailable",
              ...(retryAfterSeconds ? { retryAfterSeconds } : {})
            };
          }
          return {
            ok: false,
            reason: "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable",
            ...(retryAfterSeconds ? { retryAfterSeconds } : {})
          };
        }
        case 500:
        case 502:
          // Exa does not guarantee non-billing on 500/502 -> fail closed (no refund, no fallback).
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason: "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 502,
            clientError: "search_unavailable"
          };
        case 504:
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason: "timeout",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 504,
            clientError: "search_timeout"
          };
        default:
          await cancelResponseBodySafely(response);
          return {
            ok: false,
            reason:
              response.status >= 400 && response.status < 500
                ? "client_error"
                : "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 502,
            clientError: "search_failed"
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
          clientError: "search_timeout"
        };
      }
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "search_invalid_response"
      };
    }

    if (!isPlainRecord(parsed.value) || !Array.isArray(parsed.value.results)) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "search_invalid_response"
      };
    }

    const normalized: NormalizedSearchResult[] = [];
    for (const rawItem of parsed.value.results) {
      if (normalized.length >= numResults) {
        break;
      }
      if (!isPlainRecord(rawItem)) {
        continue;
      }
      const url = sanitizeHttpsUrl(rawItem.url);
      if (!url) {
        continue;
      }
      const title = sanitizePlainText(rawItem.title, MAX_RESULT_TITLE_LENGTH) || url;
      const snippet = extractExaSnippet(rawItem);
      const publishedDate = sanitizeIsoDate(rawItem.publishedDate);
      normalized.push({
        title,
        url,
        snippet,
        ...(publishedDate ? { publishedDate } : {})
      });
    }

    return {
      ok: true,
      data: {
        provider: "exa",
        results: normalized,
        fallbackUsed: false
      }
    };
  } finally {
    scope.dispose();
  }
}
