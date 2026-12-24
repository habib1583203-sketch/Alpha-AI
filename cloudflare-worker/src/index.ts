import {
  verifyFirebaseAuthRequest,
  type VerifyFirebaseAuthOptions,
  type VerifiedFirebaseAuthContext
} from "./firebase-auth.ts";
import {
  verifyAppCheckRequest,
  type VerifyAppCheckOptions,
  type VerifiedAppCheckContext
} from "./app-check.ts";
import {
  enforceIpBurstLimit,
  enforceUidBurstLimit,
  validateProtectedProxyRequest,
  type RateLimitBinding,
  type RequestGuardConfig
} from "./rate-limit.ts";
import {
  UserQuotaDO,
  checkAndConsumeDailyQuota,
  resolveDailyQuotaLimits,
  resolveQuotaEndpoint,
  sha256Hex,
  type DailyQuotaLimits,
  type DurableObjectNamespaceLike
} from "./user-quota-do.ts";
import {
  ReplayGuardDO,
  checkAndConsumeGlobalReplay,
  isReplayProtectedEndpoint
} from "./replay-guard-do.ts";
import { ProviderCircuitDO } from "./provider-circuit-do.ts";
import {
  generateServerDebitId,
  validateProxyPayload
} from "./proxy-contract.ts";
import {
  executeSearchWithFallback,
  executeWikimediaImageSearch,
  type DebitContext,
  type ExaCircuitBreaker
} from "./providers/orchestrator.ts";
import {
  isNonEmptySecret,
  type ProviderCallOptions
} from "./providers/types.ts";
import { isValidWikimediaUserAgent } from "./providers/wikimedia-image.ts";
import type { WorkersAiBindingLike } from "./providers/workers-ai-image.ts";
import type { QuotaEndpointKey } from "./user-quota-do.ts";

export { UserQuotaDO, ReplayGuardDO, ProviderCircuitDO };

export interface Env {
  readonly IP_BURST_LIMITER?: RateLimitBinding;
  readonly UID_BURST_LIMITER?: RateLimitBinding;
  readonly USER_QUOTA_DO?: DurableObjectNamespaceLike;
  readonly REPLAY_GUARD_DO?: DurableObjectNamespaceLike;
  readonly PROVIDER_CIRCUIT_DO?: DurableObjectNamespaceLike;
  readonly AI?: WorkersAiBindingLike;
  readonly DAILY_QUOTA_SEARCH?: string;
  readonly DAILY_QUOTA_IMAGE_SEARCH?: string;
  readonly DAILY_QUOTA_IMAGE?: string;
  readonly DAILY_TAVILY_FALLBACK_BUDGET?: string;
  readonly TAVILY_MAX_FALLBACK_IN_FLIGHT?: string;
  readonly EXA_CIRCUIT_FAILURE_THRESHOLD?: string;
  readonly EXA_CIRCUIT_COOLDOWN_MS?: string;
  // Server-side provider configuration (never stored in wrangler.toml or exposed to clients).
  readonly EXA_API_KEY?: string;
  readonly TAVILY_API_KEY?: string;
  readonly WIKIMEDIA_USER_AGENT?: string;
}

export interface WorkerRequestOptions {
  readonly env?: Env;
  readonly auth?: VerifyFirebaseAuthOptions;
  readonly appCheck?: VerifyAppCheckOptions;
  readonly guardConfig?: RequestGuardConfig;
  readonly quotaOverrides?: Partial<DailyQuotaLimits>;
  readonly nowSeconds?: number;
  readonly nowMs?: number;
  readonly providerFetchFn?: typeof fetch;
  readonly providerTimeoutMs?: number;
  readonly exaCircuitBreaker?: ExaCircuitBreaker;
}

type ProxyRouteKind = "search" | "image-search" | "image";

const SECURITY_HEADERS: Record<string, string> = {
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
  "Referrer-Policy": "no-referrer"
};

function jsonResponse(
  body: Record<string, unknown>,
  status: number,
  extraHeaders?: Record<string, string>
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...SECURITY_HEADERS,
      ...extraHeaders
    }
  });
}

function isProtectedProxyRoute(pathname: string): boolean {
  return pathname === "/v1/proxy" || pathname.startsWith("/v1/proxy/");
}

function resolveProxyRoute(
  pathname: string
): { readonly kind: ProxyRouteKind; readonly quotaEndpoint: QuotaEndpointKey } | null {
  const existing = resolveQuotaEndpoint(pathname);
  if (existing === "search") {
    return { kind: "search", quotaEndpoint: "search" };
  }
  if (existing === "image_search") {
    return { kind: "image-search", quotaEndpoint: "image_search" };
  }
  if (existing === "image") {
    return { kind: "image", quotaEndpoint: "image" };
  }
  return null;
}

function isWorkerRequestOptions(
  value: WorkerRequestOptions | VerifyFirebaseAuthOptions
): value is WorkerRequestOptions {
  return (
    "env" in value ||
    "auth" in value ||
    "appCheck" in value ||
    "guardConfig" in value ||
    "quotaOverrides" in value ||
    "nowMs" in value ||
    "providerFetchFn" in value ||
    "providerTimeoutMs" in value ||
    "exaCircuitBreaker" in value
  );
}

export async function handleWorkerRequest(
  request: Request,
  options: WorkerRequestOptions | VerifyFirebaseAuthOptions = {}
): Promise<Response> {
  let url: URL;
  try {
    url = new URL(request.url);
  } catch {
    return jsonResponse({ error: "bad_request" }, 400);
  }

  if (url.pathname === "/health") {
    if (request.method !== "GET") {
      return jsonResponse({ error: "method_not_allowed" }, 405, { Allow: "GET" });
    }

    return jsonResponse(
      {
        status: "ok",
        service: "alpha-ai-worker-skeleton",
        message: "Local Cloudflare Worker skeleton is running"
      },
      200
    );
  }

  if (isProtectedProxyRoute(url.pathname)) {
    // Keep internal refund path uniformly 404 across all HTTP methods (no Allow: POST leak).
    if (url.pathname === "/v1/proxy/refund-debit") {
      return jsonResponse({ error: "not_found" }, 404);
    }

    const workerOpts = isWorkerRequestOptions(options) ? options : {};
    const env: Env = workerOpts.env ?? {};
    const authOptions = isWorkerRequestOptions(options)
      ? options.auth ?? {}
      : options;
    const appCheckOptions = isWorkerRequestOptions(options)
      ? options.appCheck ?? {}
      : {};

    // 1. Request method, Origin policy, Content-Type, body-size (8 KB), and JSON validation
    const guardResult = await validateProtectedProxyRequest(
      request,
      workerOpts.guardConfig
    );
    if (!guardResult.ok) {
      return jsonResponse(
        { error: guardResult.error },
        guardResult.status,
        guardResult.extraHeaders
      );
    }

    // 2. Pre-authentication IP burst rate limiting (CF-Connecting-IP only)
    const ipLimitResult = await enforceIpBurstLimit(
      request,
      env.IP_BURST_LIMITER
    );
    if (!ipLimitResult.ok) {
      return jsonResponse(
        { error: ipLimitResult.error },
        ipLimitResult.status,
        ipLimitResult.extraHeaders
      );
    }

    // 3. Verify Firebase Authentication ID Token
    const authResult = await verifyFirebaseAuthRequest(request, authOptions);
    if (!authResult.ok) {
      const extraHeaders =
        authResult.status === 401
          ? { "WWW-Authenticate": 'Bearer realm="alpha-ai"' }
          : undefined;
      return jsonResponse(
        { error: authResult.error },
        authResult.status,
        extraHeaders
      );
    }

    // 4. Verify Firebase App Check Token
    const appCheckResult = await verifyAppCheckRequest(request, appCheckOptions);
    if (!appCheckResult.ok) {
      return jsonResponse(
        { error: appCheckResult.error },
        appCheckResult.status
      );
    }

    // Trusted internal security context derived strictly from verified JWTs.
    const authContext: VerifiedFirebaseAuthContext = authResult.context;
    const appCheckContext: VerifiedAppCheckContext = appCheckResult.context;

    // 5. Post-authentication UID burst protection
    const uidLimitResult = await enforceUidBurstLimit(
      authContext.uid,
      env.UID_BURST_LIMITER
    );
    if (!uidLimitResult.ok) {
      return jsonResponse(
        { error: uidLimitResult.error },
        uidLimitResult.status,
        uidLimitResult.extraHeaders
      );
    }

    // 6. Resolve endpoint and enforce explicit request-field allowlisting BEFORE quota debit.
    const route = resolveProxyRoute(url.pathname);
    if (!route) {
      return jsonResponse({ error: "not_found" }, 404);
    }

    const endpointKey = route.quotaEndpoint;
    const payloadSchemaKey: QuotaEndpointKey =
      route.kind === "image-search" ? "search" : endpointKey;

    const validatedPayload = validateProxyPayload(payloadSchemaKey, guardResult.body);
    if (!validatedPayload.ok) {
      return jsonResponse(
        { error: validatedPayload.error },
        validatedPayload.status
      );
    }

    // 6b. Strictly require a limited-use App Check token with valid `jti` on protected
    // image endpoints (`image_search` & `image`). Standard App Check fallback is removed.
    if (isReplayProtectedEndpoint(endpointKey) && !appCheckContext.jti) {
      return jsonResponse({ error: "app_check_limited_use_required" }, 403);
    }

    // 6c. Image generation remains excluded/disabled; check before ReplayGuardDO & quota debit
    // so disabled or unconfigured routes never consume single-use tokens or user quota.
    if (route.kind === "image") {
      return jsonResponse(
        {
          error: "not_implemented",
          status: "disabled",
          message:
            "Request verified, allowlisted, and rate-limited; image generation is currently disabled and no quota was consumed."
        },
        501
      );
    }

    if (
      route.kind === "search" &&
      !isNonEmptySecret(env.EXA_API_KEY) &&
      !isNonEmptySecret(env.TAVILY_API_KEY)
    ) {
      return jsonResponse(
        {
          error: "not_implemented",
          status: "unconfigured",
          message:
            "Request verified, allowlisted, and rate-limited; search provider secrets are not configured and no quota was consumed."
        },
        501
      );
    }

    if (
      route.kind === "image-search" &&
      !isValidWikimediaUserAgent(env.WIKIMEDIA_USER_AGENT)
    ) {
      return jsonResponse(
        {
          error: "not_implemented",
          status: "unconfigured",
          message:
            "Request verified, allowlisted, and rate-limited; image search User-Agent is not configured and no quota was consumed."
        },
        501
      );
    }

    // 6d. Global cross-UID & cross-endpoint App Check `jti` replay protection via 16-shard
    // ReplayGuardDO for replay-protected endpoints (`image_search` & `image`).
    // Fails closed (503) if ReplayGuardDO is missing, throws, or returns an unexpected response.
    const nowSeconds = workerOpts.nowSeconds ?? authOptions.nowSeconds;
    if (isReplayProtectedEndpoint(endpointKey)) {
      const appCheckJtiHash = await sha256Hex(appCheckContext.jti!);
      const replayOutcome = await checkAndConsumeGlobalReplay(
        env.REPLAY_GUARD_DO,
        {
          scope: endpointKey,
          jtiHash: appCheckJtiHash,
          expiresAt: appCheckContext.expiresAt,
          ...(nowSeconds !== undefined ? { nowSeconds } : {})
        }
      );
      if (!replayOutcome.ok) {
        return jsonResponse(
          { error: replayOutcome.error },
          replayOutcome.status
        );
      }
    }

    // 7. Atomic daily quota debit via SQLite-backed UserQuotaDO keyed by verified UID,
    // using an opaque server-generated debitId (never accepted from client input).
    const dailyLimits = resolveDailyQuotaLimits(env, workerOpts.quotaOverrides);
    const debitId = generateServerDebitId();
    const quotaResult = await checkAndConsumeDailyQuota(
      env.USER_QUOTA_DO,
      authContext.uid,
      {
        endpoint: endpointKey,
        limit: dailyLimits[endpointKey],
        nowSeconds,
        debitId
      }
    );
    if (!quotaResult.ok) {
      const extraHeaders = quotaResult.retryAfterSeconds
        ? { "Retry-After": quotaResult.retryAfterSeconds }
        : undefined;
      return jsonResponse(
        { error: quotaResult.error },
        quotaResult.status,
        extraHeaders
      );
    }

    const debitContext: DebitContext = {
      uid: authContext.uid,
      debitId,
      utcDate: quotaResult.utcDate,
      remaining: quotaResult.remaining,
      limit: quotaResult.limit
    };
    const providerOptions: ProviderCallOptions = {
      ...(workerOpts.providerFetchFn ? { fetchFn: workerOpts.providerFetchFn } : {}),
      ...(workerOpts.providerTimeoutMs !== undefined
        ? { timeoutMs: workerOpts.providerTimeoutMs }
        : {})
    };

    // 8. Dispatch to approved provider adapter (with bounded fallback and DO refund on
    // confirmed eligible failures only). Never exposes debitId, UID, IP, tokens, API keys,
    // circuit-breaker internals, or raw upstream error messages.
    if (route.kind === "search" && validatedPayload.endpoint === "search") {
      const outcome = await executeSearchWithFallback(
        validatedPayload.payload,
        env,
        debitContext,
        {
          ...providerOptions,
          ...(workerOpts.exaCircuitBreaker
            ? { exaCircuitBreaker: workerOpts.exaCircuitBreaker }
            : {}),
          ...(workerOpts.nowMs !== undefined ? { nowMs: workerOpts.nowMs } : {})
        }
      );
      if (!outcome.configured) {
        return jsonResponse(
          {
            error: "not_implemented",
            status: "unconfigured",
            message: "Search provider secrets are not configured."
          },
          501,
          outcome.remainingQuota !== null
            ? { "X-Alpha-Remaining-Quota": String(outcome.remainingQuota) }
            : undefined
        );
      }
      if (!outcome.result.ok) {
        const headers: Record<string, string> = {};
        if (outcome.remainingQuota !== null) {
          headers["X-Alpha-Remaining-Quota"] = String(outcome.remainingQuota);
        }
        if (outcome.result.retryAfterSeconds) {
          headers["Retry-After"] = outcome.result.retryAfterSeconds;
        }
        return jsonResponse(
          { error: outcome.result.clientError },
          outcome.result.clientStatus,
          Object.keys(headers).length > 0 ? headers : undefined
        );
      }
      return jsonResponse(
        {
          provider: outcome.result.data.provider,
          fallbackUsed: outcome.result.data.fallbackUsed,
          results: outcome.result.data.results
        },
        200,
        outcome.remainingQuota !== null
          ? { "X-Alpha-Remaining-Quota": String(outcome.remainingQuota) }
          : undefined
      );
    }

    if (route.kind === "image-search" && validatedPayload.endpoint === "search") {
      const outcome = await executeWikimediaImageSearch(
        validatedPayload.payload,
        env,
        debitContext,
        providerOptions
      );
      if (!outcome.configured) {
        return jsonResponse(
          {
            error: "not_implemented",
            status: "unconfigured",
            message: "Image search User-Agent is not configured."
          },
          501,
          outcome.remainingQuota !== null
            ? { "X-Alpha-Remaining-Quota": String(outcome.remainingQuota) }
            : undefined
        );
      }
      if (!outcome.result.ok) {
        const headers: Record<string, string> = {};
        if (outcome.remainingQuota !== null) {
          headers["X-Alpha-Remaining-Quota"] = String(outcome.remainingQuota);
        }
        if (outcome.result.retryAfterSeconds) {
          headers["Retry-After"] = outcome.result.retryAfterSeconds;
        }
        return jsonResponse(
          { error: outcome.result.clientError },
          outcome.result.clientStatus,
          Object.keys(headers).length > 0 ? headers : undefined
        );
      }
      return jsonResponse(
        {
          provider: outcome.result.data.provider,
          results: outcome.result.data.results
        },
        200,
        outcome.remainingQuota !== null
          ? { "X-Alpha-Remaining-Quota": String(outcome.remainingQuota) }
          : undefined
      );
    }

    return jsonResponse({ error: "not_found" }, 404);
  }

  return jsonResponse({ error: "not_found" }, 404);
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    return handleWorkerRequest(request, { env });
  }
};
