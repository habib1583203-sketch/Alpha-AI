import {
  DEFAULT_STREAM_CANCEL_TIMEOUT_MS,
  cancelWithTimeout,
  raceWithAbort
} from "../bounded-stream.ts";
import type { ValidatedImagePayload } from "../proxy-contract.ts";
import {
  createTimeoutScope,
  isPlainRecord,
  isTimeoutError,
  type NormalizedImageGenerationResponse,
  type ProviderCallOptions,
  type ProviderCallResult
} from "./types.ts";

export const WORKERS_AI_IMAGE_PROVIDER = "cloudflare-workers-ai" as const;
export const FLUX_SCHNELL_MODEL = "@cf/black-forest-labs/flux-1-schnell" as const;
export const DEFAULT_FLUX_STEPS = 4;
export const DEFAULT_IMAGE_PROVIDER_TIMEOUT_MS = 20_000;
export const MAX_IMAGE_OUTPUT_BYTES = 2_621_440; // 2.5 MB decoded ceiling
export const MAX_IMAGE_OUTPUT_BASE64_LENGTH = Math.ceil((MAX_IMAGE_OUTPUT_BYTES * 4) / 3) + 64;

export interface FluxSchnellInput {
  readonly prompt: string;
  readonly steps?: number;
}

export interface WorkersAiBindingLike {
  run(
    model: typeof FLUX_SCHNELL_MODEL,
    inputs: FluxSchnellInput
  ): Promise<unknown>;
}

export function isWorkersAiConfigured(
  ai: WorkersAiBindingLike | undefined
): ai is WorkersAiBindingLike {
  return Boolean(ai && typeof ai.run === "function");
}

function buildFluxPrompt(payload: ValidatedImagePayload): string {
  if (!payload.aspectRatio || payload.aspectRatio === "1:1") {
    return payload.prompt;
  }
  return `${payload.prompt}\nComposition aspect ratio: ${payload.aspectRatio}.`;
}

function detectImageMimeType(
  bytes: Uint8Array
): "image/jpeg" | "image/png" | "image/webp" | null {
  if (
    bytes.byteLength >= 3 &&
    bytes[0] === 0xff &&
    bytes[1] === 0xd8 &&
    bytes[2] === 0xff
  ) {
    return "image/jpeg";
  }
  if (
    bytes.byteLength >= 8 &&
    bytes[0] === 0x89 &&
    bytes[1] === 0x50 &&
    bytes[2] === 0x4e &&
    bytes[3] === 0x47 &&
    bytes[4] === 0x0d &&
    bytes[5] === 0x0a &&
    bytes[6] === 0x1a &&
    bytes[7] === 0x0a
  ) {
    return "image/png";
  }
  if (
    bytes.byteLength >= 12 &&
    bytes[0] === 0x52 &&
    bytes[1] === 0x49 &&
    bytes[2] === 0x46 &&
    bytes[3] === 0x46 &&
    bytes[8] === 0x57 &&
    bytes[9] === 0x45 &&
    bytes[10] === 0x42 &&
    bytes[11] === 0x50
  ) {
    return "image/webp";
  }
  return null;
}

function decodeStrictBase64Bytes(raw: string): Uint8Array | null {
  let candidate = raw.trim();
  const dataPrefixMatch = /^data:image\/[a-z0-9.+-]+;base64,/i.exec(candidate);
  if (dataPrefixMatch) {
    candidate = candidate.slice(dataPrefixMatch[0].length);
  }
  candidate = candidate.replace(/\s+/g, "");
  if (
    candidate.length === 0 ||
    candidate.length > MAX_IMAGE_OUTPUT_BASE64_LENGTH ||
    candidate.length % 4 !== 0 ||
    !/^[A-Za-z0-9+/]+={0,2}$/.test(candidate)
  ) {
    return null;
  }

  let binary: string;
  try {
    binary = atob(candidate);
  } catch {
    return null;
  }
  if (binary.length === 0 || binary.length > MAX_IMAGE_OUTPUT_BYTES) {
    return null;
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function encodeBytesToBase64(bytes: Uint8Array): string {
  const chunkSize = 0x8000;
  const parts: string[] = [];
  for (let i = 0; i < bytes.byteLength; i += chunkSize) {
    const slice = bytes.subarray(i, i + chunkSize);
    parts.push(String.fromCharCode(...slice));
  }
  return btoa(parts.join(""));
}

async function readBoundedBinaryStream(
  stream: ReadableStream<Uint8Array>,
  maxBytes: number,
  signal: AbortSignal
): Promise<
  | { readonly ok: true; readonly bytes: Uint8Array }
  | { readonly ok: false; readonly reason: "timeout" | "invalid" }
> {
  if (signal.aborted) {
    await cancelWithTimeout(() => stream.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
    return { ok: false, reason: "timeout" };
  }

  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;

  try {
    while (true) {
      const step = await raceWithAbort(reader.read(), signal);
      if (step.aborted) {
        await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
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
        await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
        return { ok: false, reason: "invalid" };
      }
      chunks.push(value);
    }
  } catch (err) {
    await cancelWithTimeout(() => reader.cancel(), DEFAULT_STREAM_CANCEL_TIMEOUT_MS);
    return {
      ok: false,
      reason: signal.aborted || isTimeoutError(err) ? "timeout" : "invalid"
    };
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // Ignore already-released reader locks.
    }
  }

  if (totalBytes === 0) {
    return { ok: false, reason: "invalid" };
  }
  const merged = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { ok: true, bytes: merged };
}

function classifyWorkersAiError(
  err: unknown
): ProviderCallResult<NormalizedImageGenerationResponse> {
  if (isTimeoutError(err)) {
    return {
      ok: false,
      reason: "timeout",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 504,
      clientError: "image_generation_timeout"
    };
  }

  const record = isPlainRecord(err) ? err : null;
  const numericStatus =
    typeof record?.status === "number" ? record.status : undefined;
  const message =
    err instanceof Error
      ? err.message
      : typeof record?.message === "string"
        ? record.message
        : "";
  const lower = message.toLowerCase();

  // Only confirmed pre-inference rate/Neuron limits qualify for automatic quota refund.
  if (
    numericStatus === 429 ||
    /\b429\b/.test(lower) ||
    lower.includes("rate limit") ||
    lower.includes("too many requests") ||
    lower.includes("neuron") ||
    lower.includes("quota exceeded") ||
    lower.includes("daily limit")
  ) {
    return {
      ok: false,
      reason: "rate_limited",
      refundable: true,
      fallbackEligible: false,
      clientStatus: 503,
      clientError: "image_generation_unavailable"
    };
  }

  if (
    numericStatus === 503 ||
    /\b503\b/.test(lower) ||
    lower.includes("overloaded") ||
    lower.includes("capacity")
  ) {
    return {
      ok: false,
      reason: "service_overloaded",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 503,
      clientError: "image_generation_unavailable"
    };
  }

  return {
    ok: false,
    reason: "api_error",
    refundable: false,
    fallbackEligible: false,
    clientStatus: 502,
    clientError: "image_generation_failed"
  };
}

/**
 * Cloudflare Workers AI image generation adapter (`@cf/black-forest-labs/flux-1-schnell`).
 * - Runs on Workers Free tier within the 10,000 free Neurons/day pool (no third-party API key).
 * - Validates returned JPEG/PNG/WEBP magic bytes and enforces bounded memory (<= 2.5 MB).
 * - Never returns fake or placeholder images on errors, timeouts, or malformed payloads.
 * - Conservative refund policy: auto-refunds only on confirmed pre-inference 429 / Neuron limits.
 */
export async function generateImageWithWorkersAi(
  payload: ValidatedImagePayload,
  ai: WorkersAiBindingLike | undefined,
  options: ProviderCallOptions = {}
): Promise<ProviderCallResult<NormalizedImageGenerationResponse>> {
  if (!isWorkersAiConfigured(ai)) {
    return {
      ok: false,
      reason: "unconfigured",
      refundable: false,
      fallbackEligible: false,
      clientStatus: 501,
      clientError: "image_generation_unconfigured"
    };
  }

  const scope = createTimeoutScope(
    options.timeoutMs ?? DEFAULT_IMAGE_PROVIDER_TIMEOUT_MS
  );
  const fluxPrompt = buildFluxPrompt(payload);

  try {
    const runStep = await raceWithAbort(
      ai.run(FLUX_SCHNELL_MODEL, {
        prompt: fluxPrompt,
        steps: DEFAULT_FLUX_STEPS
      }),
      scope.signal
    );

    if (runStep.aborted || scope.isTimedOut()) {
      return {
        ok: false,
        reason: "timeout",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 504,
        clientError: "image_generation_timeout"
      };
    }

    const rawOutput = runStep.value;
    let imageBytes: Uint8Array | null = null;
    let normalizedBase64: string | null = null;

    if (isPlainRecord(rawOutput) && typeof rawOutput.image === "string") {
      imageBytes = decodeStrictBase64Bytes(rawOutput.image);
      if (imageBytes) {
        normalizedBase64 = encodeBytesToBase64(imageBytes);
      }
    } else if (rawOutput instanceof Uint8Array) {
      if (rawOutput.byteLength > 0 && rawOutput.byteLength <= MAX_IMAGE_OUTPUT_BYTES) {
        imageBytes = rawOutput;
        normalizedBase64 = encodeBytesToBase64(rawOutput);
      }
    } else if (rawOutput instanceof ArrayBuffer) {
      if (rawOutput.byteLength > 0 && rawOutput.byteLength <= MAX_IMAGE_OUTPUT_BYTES) {
        imageBytes = new Uint8Array(rawOutput);
        normalizedBase64 = encodeBytesToBase64(imageBytes);
      }
    } else if (
      typeof ReadableStream !== "undefined" &&
      rawOutput instanceof ReadableStream
    ) {
      const streamRes = await readBoundedBinaryStream(
        rawOutput as ReadableStream<Uint8Array>,
        MAX_IMAGE_OUTPUT_BYTES,
        scope.signal
      );
      if (!streamRes.ok) {
        if (streamRes.reason === "timeout" || scope.isTimedOut()) {
          return {
            ok: false,
            reason: "timeout",
            refundable: false,
            fallbackEligible: false,
            clientStatus: 504,
            clientError: "image_generation_timeout"
          };
        }
        return {
          ok: false,
          reason: "invalid_response",
          refundable: false,
          fallbackEligible: false,
          clientStatus: 502,
          clientError: "image_generation_failed"
        };
      }
      imageBytes = streamRes.bytes;
      normalizedBase64 = encodeBytesToBase64(streamRes.bytes);
    }

    if (!imageBytes || !normalizedBase64) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_generation_failed"
      };
    }

    const mimeType = detectImageMimeType(imageBytes);
    if (!mimeType) {
      return {
        ok: false,
        reason: "invalid_response",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 502,
        clientError: "image_generation_failed"
      };
    }

    return {
      ok: true,
      data: {
        provider: WORKERS_AI_IMAGE_PROVIDER,
        model: FLUX_SCHNELL_MODEL,
        mimeType,
        imageBase64: normalizedBase64
      }
    };
  } catch (err) {
    if (scope.isTimedOut()) {
      return {
        ok: false,
        reason: "timeout",
        refundable: false,
        fallbackEligible: false,
        clientStatus: 504,
        clientError: "image_generation_timeout"
      };
    }
    return classifyWorkersAiError(err);
  } finally {
    scope.dispose();
  }
}
