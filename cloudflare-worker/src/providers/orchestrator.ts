import type { ValidatedImagePayload, ValidatedSearchPayload } from "../proxy-contract.ts";
import {
  acquireGlobalDirectFallbackLease,
  acquireGlobalProbePermit,
  recordGlobalExaFailureAndAcquireFallback,
  releaseGlobalAmbiguousProbe,
  releaseGlobalFallbackLease,
  reportGlobalProbeSuccess,
  resolveGlobalCircuitConfig,
  type GlobalCircuitSnapshot
} from "../provider-circuit-do.ts";
import {
  refundDailyQuota,
  type DurableObjectNamespaceLike,
  type QuotaEndpointKey
} from "../user-quota-do.ts";
import { searchWithExa } from "./exa-search.ts";
import { searchWithTavily } from "./tavily-search.ts";
import {
  isNonEmptySecret,
  type NormalizedImageGenerationResponse,
  type NormalizedImageSearchResponse,
  type NormalizedSearchResponse,
  type ProviderCallOptions,
  type ProviderCallResult
} from "./types.ts";
import {
  isValidWikimediaUserAgent,
  searchWikimediaImages
} from "./wikimedia-image.ts";
import {
  generateImageWithWorkersAi,
  isWorkersAiConfigured,
  type WorkersAiBindingLike
} from "./workers-ai-image.ts";

export interface ProviderEnv {
  readonly EXA_API_KEY?: string;
  readonly TAVILY_API_KEY?: string;
  readonly WIKIMEDIA_USER_AGENT?: string;
  readonly AI?: WorkersAiBindingLike;
  readonly USER_QUOTA_DO?: DurableObjectNamespaceLike;
  readonly PROVIDER_CIRCUIT_DO?: DurableObjectNamespaceLike;
  readonly DAILY_TAVILY_FALLBACK_BUDGET?: string;
  readonly TAVILY_MAX_FALLBACK_IN_FLIGHT?: string;
  readonly EXA_CIRCUIT_FAILURE_THRESHOLD?: string;
  readonly EXA_CIRCUIT_COOLDOWN_MS?: string;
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
  private readonly explicitConfig: ExaCircuitBreakerConfig;
  private readonly failureThreshold: number;
  private readonly cooldownMs: number;
  private readonly maxFallbackInFlight: number;

  private state: BreakerState = "closed";
  private epoch = 0;
  private consecutiveFailures = 0;
  private openUntilMs = 0;
  private probeInFlight = false;
  private remoteProbeLeaseExpiresAtMs = 0;
  private fallbackInFlight = 0;

  constructor(config: ExaCircuitBreakerConfig = {}) {
    this.explicitConfig = {
      ...(config.failureThreshold !== undefined
        ? {
            failureThreshold: Math.max(1, Math.floor(config.failureThreshold))
          }
        : {}),
      ...(config.cooldownMs !== undefined
        ? { cooldownMs: Math.max(1_000, Math.floor(config.cooldownMs)) }
        : {}),
      ...(config.maxFallbackInFlight !== undefined
        ? {
            maxFallbackInFlight: Math.max(
              1,
              Math.floor(config.maxFallbackInFlight)
            )
          }
        : {})
    };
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

  getExplicitConfig(): ExaCircuitBreakerConfig {
    return this.explicitConfig;
  }

  isPermitCurrent(isProbe: boolean, permitEpoch: number): boolean {
    if (permitEpoch !== this.epoch) {
      return false;
    }
    return isProbe ? this.state === "half_open" : this.state === "closed";
  }

  syncFromGlobal(
    snapshot: GlobalCircuitSnapshot,
    localProbeActive = false
  ): void {
    this.state = snapshot.state;
    this.epoch = snapshot.epoch;
    this.consecutiveFailures = snapshot.consecutiveFailures;
    this.openUntilMs = snapshot.openUntilMs;
    this.probeInFlight = snapshot.state === "half_open" && localProbeActive;
    this.remoteProbeLeaseExpiresAtMs =
      snapshot.state === "half_open" && !localProbeActive
        ? snapshot.probeLeaseExpiresAtMs
        : 0;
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
      this.remoteProbeLeaseExpiresAtMs = 0;
      return { allowed: true, isProbe: true, epoch: this.epoch };
    }

    // Half-open: reject concurrent callers unless a synced remote lease expired.
    if (this.probeInFlight || nowMs < this.remoteProbeLeaseExpiresAtMs) {
      return { allowed: false, retryAfterSeconds: "5" };
    }
    this.epoch += 1;
    this.probeInFlight = true;
    this.remoteProbeLeaseExpiresAtMs = 0;
    return { allowed: true, isProbe: true, epoch: this.epoch };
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
    permitEpoch: number,
    overrides?: { readonly failureThreshold?: number; readonly cooldownMs?: number }
  ): ExaFailureTransition {
    if (permitEpoch !== this.epoch) {
      return {
        circuitOpen: this.state !== "closed",
        allowFallback: false
      };
    }

    const effectiveFailureThreshold =
      overrides?.failureThreshold !== undefined
        ? Math.max(1, Math.floor(overrides.failureThreshold))
        : this.failureThreshold;
    const effectiveCooldownMs =
      overrides?.cooldownMs !== undefined
        ? Math.max(1_000, Math.floor(overrides.cooldownMs))
        : this.cooldownMs;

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
      this.consecutiveFailures = effectiveFailureThreshold;
      this.openUntilMs = nowMs + effectiveCooldownMs;
      return { circuitOpen: true, allowFallback: true };
    }

    if (this.state !== "closed") {
      return { circuitOpen: true, allowFallback: false };
    }

    this.consecutiveFailures += 1;
    if (this.consecutiveFailures >= effectiveFailureThreshold) {
      this.state = "open";
      this.epoch += 1;
      this.openUntilMs = nowMs + effectiveCooldownMs;
      return { circuitOpen: true, allowFallback: true };
    }

    return { circuitOpen: false, allowFallback: true };
  }

  /**
   * Releases a half-open probe slot on non-eligible/ambiguous Exa outcomes strictly if
   * the permit epoch still matches the active half_open probe (fails closed into open).
   */
  releaseAmbiguousProbe(
    nowMs: number,
    isProbe: boolean,
    permitEpoch: number,
    cooldownMs?: number
  ): void {
    if (!isProbe || permitEpoch !== this.epoch) {
      return;
    }
    if (this.state !== "half_open" || !this.probeInFlight) {
      return;
    }
    const effectiveCooldownMs =
      cooldownMs !== undefined
        ? Math.max(1_000, Math.floor(cooldownMs))
        : this.cooldownMs;
    this.probeInFlight = false;
    this.state = "open";
    this.epoch += 1;
    this.openUntilMs = nowMs + effectiveCooldownMs;
  }

  tryAcquireFallbackSlot(maxInFlight?: number): boolean {
    const effectiveMaxInFlight =
      maxInFlight !== undefined
        ? Math.max(1, Math.floor(maxInFlight))
        : this.maxFallbackInFlight;
    if (this.fallbackInFlight >= effectiveMaxInFlight) {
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
    this.remoteProbeLeaseExpiresAtMs = 0;
    this.fallbackInFlight = 0;
  }
}

export const defaultExaCircuitBreaker = new ExaCircuitBreaker();

async function refundConfirmedDebit(
  env: ProviderEnv,
  debit: DebitContext,
  endpoint: QuotaEndpointKey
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
  endpoint: QuotaEndpointKey,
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
    const globalConfig = resolveGlobalCircuitConfig(env, breaker.getExplicitConfig());
    const localPermit = breaker.acquireExaPermit(nowMs);
    if (!localPermit.allowed) {
      // Confirmed pre-dispatch rejection (local fast path, 0 DO RPCs): neither Exa nor Tavily was called.
      const shortCircuitResult: ProviderCallResult<NormalizedSearchResponse> = {
        ok: false,
        reason: "service_overloaded",
        refundable: true,
        fallbackEligible: false,
        clientStatus: 503,
        clientError: "search_unavailable",
        retryAfterSeconds: localPermit.retryAfterSeconds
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

    let isProbe = localPermit.isProbe;
    let permitEpoch = localPermit.epoch;
    let probeLeaseId: string | null = null;

    if (isProbe) {
      // Cooldown expired locally: coordinate with ProviderCircuitDO for single global half-open probe lease.
      const globalProbe = await acquireGlobalProbePermit(env.PROVIDER_CIRCUIT_DO, {
        nowMs,
        cooldownMs: globalConfig.cooldownMs,
        probeLeaseTtlMs: globalConfig.probeLeaseTtlMs
      });
      if (!globalProbe.ok) {
        // Fail closed if ProviderCircuitDO is unavailable during half-open coordination.
        breaker.releaseAmbiguousProbe(
          nowMs,
          true,
          permitEpoch,
          globalConfig.cooldownMs
        );
        const shortCircuitResult: ProviderCallResult<NormalizedSearchResponse> = {
          ok: false,
          reason: "service_overloaded",
          refundable: true,
          fallbackEligible: false,
          clientStatus: 503,
          clientError: "search_unavailable",
          retryAfterSeconds: "5"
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

      if (!globalProbe.granted) {
        breaker.syncFromGlobal(globalProbe.snapshot, false);
        const shortCircuitResult: ProviderCallResult<NormalizedSearchResponse> = {
          ok: false,
          reason: "service_overloaded",
          refundable: true,
          fallbackEligible: false,
          clientStatus: 503,
          clientError: "search_unavailable",
          retryAfterSeconds: globalProbe.retryAfterSeconds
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

      breaker.syncFromGlobal(globalProbe.snapshot, globalProbe.isProbe);
      isProbe = globalProbe.isProbe;
      permitEpoch = globalProbe.snapshot.epoch;
      probeLeaseId = globalProbe.probeLeaseId;
    }

    let exaResult: ProviderCallResult<NormalizedSearchResponse>;
    try {
      exaResult = await searchWithExa(payload, env.EXA_API_KEY, callOptions);
    } catch {
      const outcomeNowMs = options.nowMs ?? Date.now();
      if (isProbe && probeLeaseId) {
        const releaseOutcome = await releaseGlobalAmbiguousProbe(
          env.PROVIDER_CIRCUIT_DO,
          {
            epoch: permitEpoch,
            probeLeaseId,
            nowMs: outcomeNowMs,
            cooldownMs: globalConfig.cooldownMs
          }
        );
        if (releaseOutcome.ok) {
          breaker.syncFromGlobal(releaseOutcome.snapshot, false);
        } else {
          breaker.releaseAmbiguousProbe(
            outcomeNowMs,
            true,
            permitEpoch,
            globalConfig.cooldownMs
          );
        }
      } else {
        breaker.releaseAmbiguousProbe(
          outcomeNowMs,
          isProbe,
          permitEpoch,
          globalConfig.cooldownMs
        );
      }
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
      if (isProbe && probeLeaseId) {
        const reportOutcome = await reportGlobalProbeSuccess(
          env.PROVIDER_CIRCUIT_DO,
          {
            epoch: permitEpoch,
            probeLeaseId,
            nowMs: outcomeNowMs
          }
        );
        if (reportOutcome.ok) {
          breaker.syncFromGlobal(reportOutcome.snapshot, false);
        } else {
          breaker.recordExaSuccess(true, permitEpoch);
        }
      } else {
        // Healthy closed Exa request: 0 DO RPCs.
        breaker.recordExaSuccess(false, permitEpoch);
      }
      return {
        configured: true,
        result: exaResult,
        refunded: false,
        remainingQuota: debit.remaining
      };
    }

    if (exaResult.fallbackEligible) {
      if (!isProbe && !breaker.isPermitCurrent(false, permitEpoch)) {
        // Stale non-probe failure from a superseded local epoch cannot trigger fallback.
        finalResult = exaResult;
      } else if (!hasTavily) {
        breaker.recordExaEligibleFailure(outcomeNowMs, isProbe, permitEpoch, {
          failureThreshold: globalConfig.failureThreshold,
          cooldownMs: globalConfig.cooldownMs
        });
        if (isProbe && probeLeaseId) {
          const releaseOutcome = await releaseGlobalAmbiguousProbe(
            env.PROVIDER_CIRCUIT_DO,
            {
              epoch: permitEpoch,
              probeLeaseId,
              nowMs: outcomeNowMs,
              cooldownMs: globalConfig.cooldownMs
            }
          );
          if (releaseOutcome.ok) {
            breaker.syncFromGlobal(releaseOutcome.snapshot, false);
          }
        }
        finalResult = exaResult;
      } else if (!breaker.tryAcquireFallbackSlot(globalConfig.maxFallbackInFlight)) {
        if (isProbe && probeLeaseId) {
          const releaseOutcome = await releaseGlobalAmbiguousProbe(
            env.PROVIDER_CIRCUIT_DO,
            {
              epoch: permitEpoch,
              probeLeaseId,
              nowMs: outcomeNowMs,
              cooldownMs: globalConfig.cooldownMs
            }
          );
          if (releaseOutcome.ok) {
            breaker.syncFromGlobal(releaseOutcome.snapshot, false);
          } else {
            breaker.releaseAmbiguousProbe(
              outcomeNowMs,
              true,
              permitEpoch,
              globalConfig.cooldownMs
            );
          }
        } else {
          breaker.recordExaEligibleFailure(outcomeNowMs, isProbe, permitEpoch, {
            failureThreshold: globalConfig.failureThreshold,
            cooldownMs: globalConfig.cooldownMs
          });
        }
        finalResult = exaResult;
      } else {
        try {
          const globalFailure = await recordGlobalExaFailureAndAcquireFallback(
            env.PROVIDER_CIRCUIT_DO,
            {
              nowMs: outcomeNowMs,
              isProbe,
              epoch: permitEpoch,
              probeLeaseId,
              failureThreshold: globalConfig.failureThreshold,
              cooldownMs: globalConfig.cooldownMs,
              maxFallbackInFlight: globalConfig.maxFallbackInFlight,
              dailyFallbackBudget: globalConfig.dailyFallbackBudget,
              fallbackLeaseTtlMs: globalConfig.fallbackLeaseTtlMs,
              probeLeaseTtlMs: globalConfig.probeLeaseTtlMs
            }
          );

          if (!globalFailure.ok) {
            // Fail closed for Tavily fallback whenever ProviderCircuitDO is unavailable.
            breaker.recordExaEligibleFailure(outcomeNowMs, isProbe, permitEpoch, {
              failureThreshold: globalConfig.failureThreshold,
              cooldownMs: globalConfig.cooldownMs
            });
            finalResult = {
              ...exaResult,
              clientStatus: 503,
              clientError: "search_unavailable"
            };
          } else {
            breaker.syncFromGlobal(globalFailure.snapshot, false);
            if (!globalFailure.allowFallback || !globalFailure.fallbackLeaseId) {
              finalResult = {
                ...exaResult,
                ...(globalFailure.retryAfterSeconds
                  ? { retryAfterSeconds: globalFailure.retryAfterSeconds }
                  : {})
              };
            } else {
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
                await releaseGlobalFallbackLease(
                  env.PROVIDER_CIRCUIT_DO,
                  globalFailure.fallbackLeaseId
                );
              }
            }
          }
        } finally {
          breaker.releaseFallbackSlot();
        }
      }
    } else {
      if (isProbe && probeLeaseId) {
        const releaseOutcome = await releaseGlobalAmbiguousProbe(
          env.PROVIDER_CIRCUIT_DO,
          {
            epoch: permitEpoch,
            probeLeaseId,
            nowMs: outcomeNowMs,
            cooldownMs: globalConfig.cooldownMs
          }
        );
        if (releaseOutcome.ok) {
          breaker.syncFromGlobal(releaseOutcome.snapshot, false);
        } else {
          breaker.releaseAmbiguousProbe(
            outcomeNowMs,
            true,
            permitEpoch,
            globalConfig.cooldownMs
          );
        }
      } else {
        breaker.releaseAmbiguousProbe(
          outcomeNowMs,
          isProbe,
          permitEpoch,
          globalConfig.cooldownMs
        );
      }
      finalResult = exaResult;
    }
  } else {
    // Tavily-only mode: still enforce local slot + ProviderCircuitDO global concurrency & daily budget.
    const globalConfig = resolveGlobalCircuitConfig(env, breaker.getExplicitConfig());
    if (!breaker.tryAcquireFallbackSlot(globalConfig.maxFallbackInFlight)) {
      finalResult = {
        ok: false,
        reason: "service_overloaded",
        refundable: true,
        fallbackEligible: false,
        clientStatus: 503,
        clientError: "search_unavailable",
        retryAfterSeconds: "5"
      };
    } else {
      try {
        const directLease = await acquireGlobalDirectFallbackLease(
          env.PROVIDER_CIRCUIT_DO,
          {
            nowMs,
            maxFallbackInFlight: globalConfig.maxFallbackInFlight,
            dailyFallbackBudget: globalConfig.dailyFallbackBudget,
            fallbackLeaseTtlMs: globalConfig.fallbackLeaseTtlMs
          }
        );

        if (!directLease.ok) {
          finalResult = {
            ok: false,
            reason: "service_overloaded",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable",
            retryAfterSeconds: "5"
          };
        } else if (!directLease.allowFallback || !directLease.fallbackLeaseId) {
          finalResult = {
            ok: false,
            reason:
              directLease.denyReason === "budget_exhausted"
                ? "quota_exhausted"
                : "service_overloaded",
            refundable: true,
            fallbackEligible: false,
            clientStatus: 503,
            clientError: "search_unavailable",
            ...(directLease.retryAfterSeconds
              ? { retryAfterSeconds: directLease.retryAfterSeconds }
              : {})
          };
        } else {
          try {
            const tavilyResult = await searchWithTavily(
              payload,
              env.TAVILY_API_KEY,
              callOptions
            );
            if (tavilyResult.ok) {
              return {
                configured: true,
                result: tavilyResult,
                refunded: false,
                remainingQuota: debit.remaining
              };
            }
            finalResult = tavilyResult;
          } finally {
            await releaseGlobalFallbackLease(
              env.PROVIDER_CIRCUIT_DO,
              directLease.fallbackLeaseId
            );
          }
        }
      } finally {
        breaker.releaseFallbackSlot();
      }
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
      "image_search"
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
    "image_search",
    result
  );

  return {
    configured: true,
    result,
    refunded,
    remainingQuota
  };
}

/**
 * Executes Cloudflare Workers AI image generation (`@cf/black-forest-labs/flux-1-schnell`)
 * when `env.AI` is configured. Refunds once only on confirmed pre-execution failures.
 */
export async function executeWorkersAiImageGeneration(
  payload: ValidatedImagePayload,
  env: ProviderEnv,
  debit: DebitContext,
  options: ProviderCallOptions = {}
): Promise<OrchestratedOutcome<NormalizedImageGenerationResponse>> {
  if (!isWorkersAiConfigured(env.AI)) {
    const { refunded, remainingQuota } = await refundConfirmedDebit(
      env,
      debit,
      "image"
    );
    return { configured: false, refunded, remainingQuota };
  }

  const result = await generateImageWithWorkersAi(payload, env.AI, options);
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
