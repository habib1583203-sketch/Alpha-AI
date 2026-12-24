export const DEFAULT_STREAM_CANCEL_TIMEOUT_MS = 250;
export const DEFAULT_CACHE_PUT_TIMEOUT_MS = 250;

export type BoundedTextReadResult =
  | { readonly ok: true; readonly text: string }
  | { readonly ok: false; readonly reason: "timeout" | "too_large" | "stream_error" };

function parseDeclaredContentLength(response: Response): number | null {
  const header = response.headers.get("Content-Length");
  if (!header) {
    return null;
  }
  const trimmed = header.trim();
  if (!/^\d+$/.test(trimmed)) {
    return null;
  }
  const parsed = Number.parseInt(trimmed, 10);
  return Number.isSafeInteger(parsed) ? parsed : null;
}

/**
 * Runs an async side-effect operation (stream cancellation, non-fatal edge cache put, etc.)
 * within a bounded wall-clock timeout, clearing the timer on settlement and swallowing any
 * synchronous, immediate, or late promise rejections so callers never hang or leak rejections.
 */
export async function settleWithTimeout(
  fn: () => Promise<unknown>,
  timeoutMs = DEFAULT_STREAM_CANCEL_TIMEOUT_MS
): Promise<void> {
  const safeWaitMs =
    typeof timeoutMs === "number" && Number.isFinite(timeoutMs) && timeoutMs > 0
      ? Math.min(Math.max(10, timeoutMs), 2_000)
      : DEFAULT_STREAM_CANCEL_TIMEOUT_MS;
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    const operationPromise = Promise.resolve()
      .then(fn)
      .catch(() => {
        // Ignore synchronous throws, immediate rejections, and late rejections.
      });
    await Promise.race([
      operationPromise,
      new Promise<void>((resolve) => {
        timer = setTimeout(resolve, safeWaitMs);
      })
    ]);
  } finally {
    if (timer !== undefined) {
      clearTimeout(timer);
    }
  }
}

/**
 * Invokes a stream cancellation callback while guaranteeing the promise settles within
 * a bounded timeout window and swallowing rejections so handlers never hang or leak
 * unhandled rejections.
 */
export async function cancelWithTimeout(
  cancelFn: () => Promise<unknown>,
  timeoutMs = DEFAULT_STREAM_CANCEL_TIMEOUT_MS
): Promise<void> {
  await settleWithTimeout(cancelFn, timeoutMs);
}

/**
 * Races an async read operation against an optional AbortSignal, detaching the listener
 * upon settlement and suppressing late rejections on aborted promises.
 */
export function raceWithAbort<T>(
  promise: Promise<T>,
  signal: AbortSignal | undefined
): Promise<{ readonly aborted: false; readonly value: T } | { readonly aborted: true }> {
  if (!signal) {
    return promise.then((value) => ({ aborted: false as const, value }));
  }
  if (signal.aborted) {
    promise.catch(() => {});
    return Promise.resolve({ aborted: true as const });
  }

  return new Promise((resolve, reject) => {
    const onAbort = () => {
      promise.catch(() => {});
      resolve({ aborted: true });
    };
    signal.addEventListener("abort", onAbort, { once: true });
    promise.then(
      (value) => {
        signal.removeEventListener("abort", onAbort);
        resolve({ aborted: false, value });
      },
      (err) => {
        signal.removeEventListener("abort", onAbort);
        if (signal.aborted) {
          resolve({ aborted: true });
        } else {
          reject(err);
        }
      }
    );
  });
}

function isAbortLikeError(err: unknown): boolean {
  if (!err || typeof err !== "object") {
    return false;
  }
  const name = (err as { name?: unknown }).name;
  return name === "AbortError" || name === "TimeoutError";
}

/**
 * Reads a response body as strict UTF-8 text enforcing:
 * - Content-Length precheck (both streamed and bodyless responses)
 * - Exact streamed byte ceiling
 * - Active AbortSignal racing on every read operation
 * - Bounded stream cancellation on abort, oversize, or read error
 */
export async function readBoundedTextResponse(
  response: Response,
  maxBytes: number,
  signal?: AbortSignal,
  cancelTimeoutMs = DEFAULT_STREAM_CANCEL_TIMEOUT_MS
): Promise<BoundedTextReadResult> {
  if (signal?.aborted) {
    if (response.body) {
      await cancelWithTimeout(() => response.body!.cancel(), cancelTimeoutMs);
    }
    return { ok: false, reason: "timeout" };
  }

  const declaredLength = parseDeclaredContentLength(response);
  if (declaredLength !== null && declaredLength > maxBytes) {
    if (response.body) {
      await cancelWithTimeout(() => response.body!.cancel(), cancelTimeoutMs);
    }
    return { ok: false, reason: "too_large" };
  }

  if (!response.body) {
    try {
      const textResult = await raceWithAbort(response.text(), signal);
      if (textResult.aborted) {
        return { ok: false, reason: "timeout" };
      }
      if (new TextEncoder().encode(textResult.value).byteLength > maxBytes) {
        return { ok: false, reason: "too_large" };
      }
      return { ok: true, text: textResult.value };
    } catch (err) {
      return {
        ok: false,
        reason: signal?.aborted || isAbortLikeError(err) ? "timeout" : "stream_error"
      };
    }
  }

  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;

  try {
    while (true) {
      if (signal?.aborted) {
        await cancelWithTimeout(() => reader.cancel(), cancelTimeoutMs);
        return { ok: false, reason: "timeout" };
      }

      const step = await raceWithAbort(reader.read(), signal);
      if (step.aborted) {
        await cancelWithTimeout(() => reader.cancel(), cancelTimeoutMs);
        return { ok: false, reason: "timeout" };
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
        await cancelWithTimeout(() => reader.cancel(), cancelTimeoutMs);
        return { ok: false, reason: "too_large" };
      }
      chunks.push(value);
    }
  } catch (err) {
    await cancelWithTimeout(() => reader.cancel(), cancelTimeoutMs);
    return {
      ok: false,
      reason: signal?.aborted || isAbortLikeError(err) ? "timeout" : "stream_error"
    };
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // Ignore already-released reader locks.
    }
  }

  const merged = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }

  try {
    const text = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(merged);
    return { ok: true, text };
  } catch {
    return { ok: false, reason: "stream_error" };
  }
}
