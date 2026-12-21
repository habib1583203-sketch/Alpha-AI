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

export const TAVILY_SEARCH_ENDPOINT = "https://api.tavily.com/search";
export const TAVILY_SEARCH_DEPTH = "basic" as const;

/**
 * Tavily Search API adapter (fallback web search provider).
 * - Fixed official HTTPS endpoint (never accepts client URLs).
 * - Uses server-side TAVILY_API_KEY exclusively via Authorization: Bearer header.
 * - Uses Basic search depth (1 credit/request).
 * - Single shared 8,000 ms timeout covers headers AND full response-body reading.
 * - Provider-specific refund safety:
 *   - 401/403 (auth rejected), 429 (rate limited), 432 (monthly plan limit), 433 (PAYG limit):
 *     refundable (rejected before fulfillment) with no retry loops.
 *   - 500, 502, 503 (no published non-billing guarantee), 504, timeouts, network errors,
 *     400, invalid JSON: NON-refundable (fail closed).
 */
export async function searchWithTavily(
  payload: ValidatedSearchPayload,
  apiKey: string | undefined,
  options: ProviderCallOptions = {}
): Promise<ProviderCallResult<NormalizedSearchResponse>> {
  if (!isNonEmptySecret(apiKey)) {
    return {
      ok: false,
      reason: "unconfigured",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 501,
      clientError: "provider_not_configured"
    };
  }

  const fetchFn = options.fetchFn ?? fetch;
  const timeoutMs = options.timeoutMs ?? DEFAULT_PROVIDER_TIMEOUT_MS;
  const maxResults = clampMaxResults(payload.maxResults, 5);
  const scope = createTimeoutScope(timeoutMs);
  let response: Response | undefined;

  try {
    try {
      response = await fetchWithScope(
        fetchFn,
        TAVILY_SEARCH_ENDPOINT,
        {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Authorization: `Bearer ${apiKey.trim()}`
          },
          body: JSON.stringify({
            query: payload.query,
            search_depth: TAVILY_SEARCH_DEPTH,
            max_results: maxResults,
            include_answer: false,
            include_raw_content: false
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
      await cancelResponseBodySafely(response);
      switch (response.status) {
        case 401:
        case 403:
          return {
            ok: false,
            reason: "auth_error",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable"
          };
        case 429:
          return {
            ok: false,
            reason: "rate_limited",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable",
            ...(retryAfterSeconds ? { retryAfterSeconds } : {})
          };
        case 432:
        case 433:
          // Plan monthly limit (432) or PAYG cap (433) — never retry.
          return {
            ok: false,
            reason: "quota_exhausted",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable"
          };
        case 500:
        case 502:
        case 503:
          // Tavily does not publish explicit non-billing guarantees on 500/502/503 -> fail closed.
          return {
            ok: false,
            reason: "server_error",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 502,
            clientError: "search_unavailable"
          };
        case 504:
          return {
            ok: false,
            reason: "timeout",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 504,
            clientError: "search_timeout"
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
      if (normalized.length >= maxResults) {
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
      const snippet = sanitizePlainText(rawItem.content, MAX_RESULT_SNIPPET_LENGTH);
      const publishedDate = sanitizeIsoDate(rawItem.published_date);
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
        provider: "tavily",
        results: normalized,
        fallbackUsed: false
      }
    };
  } finally {
    scope.dispose();
  }
}
