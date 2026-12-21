import type { ValidatedSearchPayload } from "../proxy-contract.ts";
import {
  refundDailyQuota,
  type DurableObjectNamespaceLike
} from "../user-quota-do.ts";
import { searchWithExa } from "./exa-search.ts";
import { searchWithTavily } from "./tavily-search.ts";
import {
  isNonEmptySecret,
  type NormalizedImageSearchResponse,
  type NormalizedSearchResponse,
  type ProviderCallOptions,
  type ProviderCallResult
} from "./types.ts";
import {
  isValidWikimediaUserAgent,
  searchWikimediaImages
} from "./wikimedia-image.ts";

export interface ProviderEnv {
  readonly EXA_API_KEY?: string;
  readonly TAVILY_API_KEY?: string;
  readonly WIKIMEDIA_USER_AGENT?: string;
  readonly USER_QUOTA_DO?: DurableObjectNamespaceLike;
}

export interface DebitContext {
  readonly uid: string;
  readonly debitId: string;
  readonly utcDate: string;
  readonly remaining: number;
  readonly limit: number;
}

export type OrchestratedOutcome<T> =
  | {
      readonly configured: false;
      readonly refunded: boolean;
      readonly remainingQuota: number | null;
    }
  | {
      readonly configured: true;
      readonly result: ProviderCallResult<T>;
      readonly refunded: boolean;
      readonly remainingQuota: number | null;
    };

export interface ExaCircuitBreakerConfig {
  readonly failureThreshold?: number;
  readonly cooldownMs?: number;
  readonly maxFallbackInFlight?: number;
}

export interface OrchestratorOptions extends ProviderCallOptions {
  readonly exaCircuitBreaker?: ExaCircuitBreaker;
  readonly nowMs?: number;
}

export const DEFAULT_EXA_FAILURE_THRESHOLD = 2;
export const DEFAULT_EXA_COOLDOWN_MS = 60_000; // 60s conservative cooldown
export const DEFAULT_MAX_FALLBACK_IN_FLIGHT = 2; // per-isolate concurrent Tavily cap

type BreakerState = "closed" | "open" | "half_open";

type ExaPermit =
  | { readonly allowed: true; readonly isProbe: boolean; readonly epoch: number }
  | { readonly allowed: false; readonly retryAfterSeconds: string };

export interface ExaFailureTransition {
  readonly circuitOpen: boolean;
  readonly allowFallback: boolean;
}

/**
 * Bounded, per-isolate circuit breaker protecting Tavily free credits from repeated
 * Exa failures and concurrent fallback bursts.
 * Uses an explicit closed/open/half_open state machine with a monotonic transition epoch
 * so late/stale in-flight responses cannot reopen, close, or leak fallback calls across
 * superseded states.
 * Stores strictly scalar counters/timestamps/state — NEVER secrets, UIDs, debit IDs, or queries.
 */
export class ExaCircuitBreaker {
  private readonly failureThreshold: number;
  private readonly cooldownMs: number;
  private readonly maxFallbackInFlight: number;

  private state: BreakerState = "closed";
  private epoch = 0;
  private consecutiveFailures = 0;
  private openUntilMs = 0;
  private probeInFlight = false;
  private fallbackInFlight = 0;

  constructor(config: ExaCircuitBreakerConfig = {}) {
    this.failureThreshold = Math.max(
      1,
      Math.floor(config.failureThreshold ?? DEFAULT_EXA_FAILURE_THRESHOLD)
    );
    this.cooldownMs = Math.max(
      1_000,
      Math.floor(config.cooldownMs ?? DEFAULT_EXA_COOLDOWN_MS)
    );
    this.maxFallbackInFlight = Math.max(
      1,
      Math.floor(config.maxFallbackInFlight ?? DEFAULT_MAX_FALLBACK_IN_FLIGHT)
    );
  }

  acquireExaPermit(nowMs: number): ExaPermit {
    if (this.state === "closed") {
      return { allowed: true, isProbe: false, epoch: this.epoch };
    }

    if (this.state === "open") {
      if (nowMs < this.openUntilMs) {
        const remainingSeconds = Math.max(
          1,
          Math.ceil((this.openUntilMs - nowMs) / 1000)
        );
        return { allowed: false, retryAfterSeconds: String(remainingSeconds) };
      }
      // Cooldown expired: transition to half_open and admit strictly one probe.
      this.state = "half_open";
      this.epoch += 1;
      this.probeInFlight = true;
      return { allowed: true, isProbe: true, epoch: this.epoch };
    }

    // Half-open with active probe: reject concurrent callers without invoking upstream.
    return { allowed: false, retryAfterSeconds: "5" };
  }

  /**
   * Records a successful Exa response strictly if its permit epoch still matches the
   * current breaker epoch. A non-probe request from an earlier closed epoch can never
   * close an open or half_open circuit or perturb probeInFlight.
   */
  recordExaSuccess(isProbe: boolean, permitEpoch: number): void {
    if (permitEpoch !== this.epoch) {
      return;
    }

    if (isProbe) {
      if (this.state !== "half_open" || !this.probeInFlight) {
        return;
      }
      this.state = "closed";
      this.epoch += 1;
      this.consecutiveFailures = 0;
      this.openUntilMs = 0;
      this.probeInFlight = false;
      return;
    }

    if (this.state !== "closed") {
      return;
    }
    this.consecutiveFailures = 0;
  }

  /**
   * Records a confirmed eligible Exa failure (401/403/402/429/503 SERVICE_OVERLOADED).
   * Returns whether the circuit is open and whether THIS specific failure is permitted to
   * attempt a single bounded Tavily fallback.
   * - Stale permits from superseded epochs never mutate state and never allow fallback.
   * - While closed, failures below threshold remain eligible for bounded fallback.
   * - The exact failure that transitions closed -> open or fails the active half-open probe
   *   is permitted one bounded fallback while incrementing epoch to block in-flight peers.
   */
  recordExaEligibleFailure(
    nowMs: number,
    isProbe: boolean,
    permitEpoch: number
  ): ExaFailureTransition {
    if (permitEpoch !== this.epoch) {
      return {
        circuitOpen: this.state !== "closed",
        allowFallback: false
      };
    }

    if (isProbe) {
      if (this.state !== "half_open" || !this.probeInFlight) {
        return {
          circuitOpen: this.state !== "closed",
          allowFallback: false
        };
      }
      this.probeInFlight = false;
      this.state = "open";
      this.epoch += 1;
      this.consecutiveFailures = this.failureThreshold;
      this.openUntilMs = nowMs + this.cooldownMs;
      return { circuitOpen: true, allowFallback: true };
    }

    if (this.state !== "closed") {
      return { circuitOpen: true, allowFallback: false };
    }

    this.consecutiveFailures += 1;
    if (this.consecutiveFailures >= this.failureThreshold) {
      this.state = "open";
      this.epoch += 1;
      this.openUntilMs = nowMs + this.cooldownMs;
      return { circuitOpen: true, allowFallback: true };
    }

    return { circuitOpen: false, allowFallback: true };
  }

  /**
   * Releases a half-open probe slot on non-eligible/ambiguous Exa outcomes strictly if
   * the permit epoch still matches the active half_open probe (fails closed into open).
   */
  releaseAmbiguousProbe(nowMs: number, isProbe: boolean, permitEpoch: number): void {
    if (!isProbe || permitEpoch !== this.epoch) {
      return;
    }
    if (this.state !== "half_open" || !this.probeInFlight) {
      return;
    }
    this.probeInFlight = false;
    this.state = "open";
    this.epoch += 1;
    this.openUntilMs = nowMs + this.cooldownMs;
  }

  tryAcquireFallbackSlot(): boolean {
    if (this.fallbackInFlight >= this.maxFallbackInFlight) {
      return false;
    }
    this.fallbackInFlight += 1;
    return true;
  }

  releaseFallbackSlot(): void {
    if (this.fallbackInFlight > 0) {
      this.fallbackInFlight -= 1;
    }
  }

  reset(): void {
    this.state = "closed";
    this.epoch += 1;
    this.consecutiveFailures = 0;
    this.openUntilMs = 0;
    this.probeInFlight = false;
    this.fallbackInFlight = 0;
  }
}

export const defaultExaCircuitBreaker = new ExaCircuitBreaker();

async function refundConfirmedDebit(
  env: ProviderEnv,
  debit: DebitContext,
  endpoint: "search" | "image"
): Promise<{ readonly refunded: boolean; readonly remainingQuota: number | null }> {
  const refundOutcome = await refundDailyQuota(env.USER_QUOTA_DO, debit.uid, {
    debitId: debit.debitId,
    endpoint,
    utcDate: debit.utcDate
  });

  if (refundOutcome.ok) {
    // Use ONLY the authoritative post-refund count returned by UserQuotaDO;
    // never calculate remaining quota from a stale pre-call snapshot.
    const authoritativeRemaining =
      typeof refundOutcome.usedCount === "number"
        ? Math.max(0, debit.limit - refundOutcome.usedCount)
        : null;
    return { refunded: true, remainingQuota: authoritativeRemaining };
  }

  // Never silently claim success or emit a guessed quota when refund fails.
  return { refunded: false, remainingQuota: null };
}

async function maybeRefundOnEligibleFailure<T>(
  env: ProviderEnv,
  debit: DebitContext,
  endpoint: "search" | "image",
  result: ProviderCallResult<T>
): Promise<{ readonly refunded: boolean; readonly remainingQuota: number | null }> {
  if (result.ok || !result.refundable) {
    return { refunded: false, remainingQuota: debit.remaining };
  }
  return await refundConfirmedDebit(env, debit, endpoint);
}

/**
 * Executes web search using Exa (primary, Lite mode) with bounded single-shot fallback
 * to Tavily (Basic mode) protected by a per-isolate circuit breaker/cooldown.
 * - Pre-dispatch circuit-open short-circuits refund the debit without calling Exa or Tavily.
 * - After cooldown expires, a single half-open probe restores eligible fallback.
 * - Concurrent requests cannot trigger unbounded Tavily fallback bursts.
 * - Never adds retry loops and never stores secrets or user queries in breaker state.
 */
export async function executeSearchWithFallback(
  payload: ValidatedSearchPayload,
  env: ProviderEnv,
  debit: DebitContext,
  options: OrchestratorOptions = {}
): Promise<OrchestratedOutcome<NormalizedSearchResponse>> {
  const hasExa = isNonEmptySecret(env.EXA_API_KEY);
  const hasTavily = isNonEmptySecret(env.TAVILY_API_KEY);

  if (!hasExa && !hasTavily) {
    // Defensive refund if caller reached orchestrator after debit without config.
    const { refunded, remainingQuota } = await refundConfirmedDebit(
      env,
      debit,
      "search"
    );
    return { configured: false, refunded, remainingQuota };
  }

  const breaker = options.exaCircuitBreaker ?? defaultExaCircuitBreaker;
  const nowMs = options.nowMs ?? Date.now();
  const callOptions: ProviderCallOptions = {
    ...(options.fetchFn ? { fetchFn: options.fetchFn } : {}),
    ...(options.timeoutMs !== undefined ? { timeoutMs: options.timeoutMs } : {})
  };

  let finalResult: ProviderCallResult<NormalizedSearchResponse>;

  if (hasExa) {
    const permit = breaker.acquireExaPermit(nowMs);
    if (!permit.allowed) {
      // Confirmed pre-dispatch rejection: neither Exa nor Tavily was called.
      const shortCircuitResult: ProviderCallResult<NormalizedSearchResponse> = {
        ok: false,
        reason: "service_overloaded",
        refundable: true,
        fallbackEligible: false,
        clientStatus: 503,
        clientError: "search_unavailable",
        retryAfterSeconds: permit.retryAfterSeconds
      };
      const { refunded, remainingQuota } = await refundConfirmedDebit(
        env,
        debit,
        "search"
      );
      return {
        configured: true,
        result: shortCircuitResult,
        refunded,
        remainingQuota
      };
    }

    let exaResult: ProviderCallResult<NormalizedSearchResponse>;
    try {
      exaResult = await searchWithExa(payload, env.EXA_API_KEY, callOptions);
    } catch {
      const outcomeNowMs = options.nowMs ?? Date.now();
      breaker.releaseAmbiguousProbe(outcomeNowMs, permit.isProbe, permit.epoch);
      return {
        configured: true,
        result: {
          ok: false,
          reason: "network_error",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 502,
          clientError: "search_unavailable"
        },
        refunded: false,
        remainingQuota: debit.remaining
      };
    }

    const outcomeNowMs = options.nowMs ?? Date.now();

    if (exaResult.ok) {
      breaker.recordExaSuccess(permit.isProbe, permit.epoch);
      return {
        configured: true,
        result: exaResult,
        refunded: false,
        remainingQuota: debit.remaining
      };
    }

    if (exaResult.fallbackEligible) {
      // Record failure BEFORE deciding fallback. Only the transition returned with
      // allowFallback === true may invoke Tavily; late failures from earlier epochs
      // cannot trigger additional fallback waves after the circuit has opened.
      const transition = breaker.recordExaEligibleFailure(
        outcomeNowMs,
        permit.isProbe,
        permit.epoch
      );

      if (transition.allowFallback && hasTavily && breaker.tryAcquireFallbackSlot()) {
        try {
          const tavilyResult = await searchWithTavily(
            payload,
            env.TAVILY_API_KEY,
            callOptions
          );
          if (tavilyResult.ok) {
            return {
              configured: true,
              result: {
                ok: true,
                data: {
                  ...tavilyResult.data,
                  fallbackUsed: true
                }
              },
              refunded: false,
              remainingQuota: debit.remaining
            };
          }
          finalResult = tavilyResult;
        } finally {
          breaker.releaseFallbackSlot();
        }
      } else {
        finalResult = exaResult;
      }
    } else {
      breaker.releaseAmbiguousProbe(outcomeNowMs, permit.isProbe, permit.epoch);
      finalResult = exaResult;
    }
  } else {
    finalResult = await searchWithTavily(payload, env.TAVILY_API_KEY, callOptions);
    if (finalResult.ok) {
      return {
        configured: true,
        result: finalResult,
        refunded: false,
        remainingQuota: debit.remaining
      };
    }
  }

  const { refunded, remainingQuota } = await maybeRefundOnEligibleFailure(
    env,
    debit,
    "search",
    finalResult
  );

  return {
    configured: true,
    result: finalResult,
    refunded,
    remainingQuota
  };
}

/**
 * Executes Wikimedia Commons image search when a compliant descriptive User-Agent is configured.
 * Refunds once only on confirmed eligible pre-execution failures.
 */
export async function executeWikimediaImageSearch(
  payload: ValidatedSearchPayload,
  env: ProviderEnv,
  debit: DebitContext,
  options: ProviderCallOptions = {}
): Promise<OrchestratedOutcome<NormalizedImageSearchResponse>> {
  if (!isValidWikimediaUserAgent(env.WIKIMEDIA_USER_AGENT)) {
    const { refunded, remainingQuota } = await refundConfirmedDebit(
      env,
      debit,
      "image"
    );
    return { configured: false, refunded, remainingQuota };
  }

  const result = await searchWikimediaImages(
    payload,
    env.WIKIMEDIA_USER_AGENT,
    options
  );
  if (result.ok) {
    return {
      configured: true,
      result,
      refunded: false,
      remainingQuota: debit.remaining
    };
  }

  const { refunded, remainingQuota } = await maybeRefundOnEligibleFailure(
    env,
    debit,
    "image",
    result
  );

  return {
    configured: true,
    result,
    refunded,
    remainingQuota
  };
}
