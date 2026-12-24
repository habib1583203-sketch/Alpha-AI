# Alpha AI — Cloudflare Worker Backend

Cloudflare Workers security proxy, quota ledger, replay guard, circuit breaker, and Workers AI image adapter for **Alpha AI**.

## Endpoints & Request Pipeline

- `GET /health` → Public HTTP `200` JSON liveness response (`Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, no permissive CORS, no secrets). Non-`GET` returns `405` (`Allow: GET`).
- `POST /v1/proxy/refund-debit` → **Not exposed** on the public Worker router (returns `404`). Internal to `UserQuotaDO` only.
- `/v1/proxy/*` executes strict ordered protection:
  1. **Request Guards (`src/rate-limit.ts`)**: `POST`-only (`405`), explicit `Origin` policy (`403` on unexpected browser origins; native Android requests omit `Origin`), `Content-Type: application/json` (`415`), `Content-Length` + streaming byte cap `<= 8192` bytes (`413`/`400`), valid UTF-8 plain JSON object (`400`).
  2. **Pre-Auth IP Burst Limiter (`IP_BURST_LIMITER`)**: Uses `CF-Connecting-IP` only (30 req/60s; fails closed `403`/`503`/`429`).
  3. **Firebase Authentication (`src/firebase-auth.ts`)**: Verifies `Authorization: Bearer <Firebase ID Token>` for project `gen-lang-client-0640735706` (`401`/`503`).
  4. **Firebase App Check (`src/app-check.ts`)**: Verifies `X-Firebase-AppCheck` for project number `357860242935` / Android App ID `1:357860242935:android:85d849c1c9b82c4a706af2` (`403`/`503`).
  5. **Post-Auth UID Burst Limiter (`UID_BURST_LIMITER`)**: Keyed strictly by verified Firebase UID (15 req/60s; `429`/`503`).
  6. **Payload Allowlisting (`src/proxy-contract.ts`)**: Rejects unexpected fields (including client-supplied `uid`, `ip`, `quota`, `debitId`, `__proto__`), control characters, and oversized strings with `400 invalid_request`:
     - `/v1/proxy/search`: `{ query: string (1..500), maxResults?: int (1..10) }`
     - `/v1/proxy/image-search`: `{ query: string (1..500), maxResults?: int (1..10) }`
     - `/v1/proxy/image`: `{ prompt: string (1..1000), aspectRatio?: "1:1" | "16:9" | "9:16" | "4:3" | "3:4" }`
  7. **Mandatory Limited-Use App Check Enforcement (`src/index.ts`)**:
     - `/v1/proxy/image-search` and `/v1/proxy/image` **require** a limited-use App Check token containing a valid `jti` claim (`403 app_check_limited_use_required` when missing — standard App Check fallback is disabled on both Worker and Android).
     - `/v1/proxy/search` continues to accept standard App Check tokens.
  8. **Pre-Debit Availability & Config Check (`src/index.ts`)**: `/v1/proxy/image` returns `501 status: "disabled"` (currently excluded) and missing secrets on `/v1/proxy/search` or `/v1/proxy/image-search` return `501 status: "unconfigured"` **before** consuming replay tokens or daily quota.
  9. **Unified Global Replay Protection (`src/replay-guard-do.ts` / `ReplayGuardDO`)**: 16-shard SQLite DO (`replay-shard:0`..`f`) enforcing global `token_id_hash` uniqueness (`PRIMARY KEY (token_id_hash)`) so a consumed limited-use token cannot be replayed across UIDs or endpoints (`image_search` / `image`). Bounded `LIMIT 200` alarms clean expired rows automatically. Fails closed (`503`) if unavailable.
  10. **Endpoint-Separated Atomic Daily Quota (`src/user-quota-do.ts` / `UserQuotaDO`)**: Server-generated CSPRNG `debitId`, UID-isolated SQLite `transactionSync`, and separated daily UTC counters (`search: 20`, `image_search: 5`, `image: 5`). Returns `X-Alpha-Remaining-Quota`.
  11. **Provider Dispatch (`src/providers/`)**:
      - `/v1/proxy/search` → **Exa** (primary) with **Tavily** bounded fallback coordinated by `ProviderCircuitDO` (`closed`/`open`/`half_open`, single global half-open probe lease, global concurrent limit, and `DAILY_TAVILY_FALLBACK_BUDGET = 25`).
      - `/v1/proxy/image-search` → **Wikimedia Commons** (HTTPS media URLs + license/author attribution).
      - `/v1/proxy/image` → **Currently disabled (`501 status: "disabled"`)** per Phase G scope; adapter remains unexposed at the router until explicitly enabled.

## Conservative Quota Refund Policy (`refundDailyQuota`)

- **Auto-refunded (single idempotent refund per `debitId`):**
  - Pre-dispatch rejections (open Exa circuit breaker, exhausted Tavily fallback budget/concurrency slot, unconfigured guard).
  - Confirmed pre-inference rate/quota limit rejections (HTTP `429` or explicit rate-limit / Neuron allocation errors).
- **Not auto-refunded:**
  - Successful responses, `4xx` client errors, ambiguous `504` / `TimeoutError` / `AbortError` outcomes, and mid-execution `500`/`502`/`503` failures.

## Configuration & Secrets Checklist

No API keys or secrets are stored in `wrangler.toml`, `src/`, `app/`, or `.env.example`.

| Item | Where Configured | Required For | Status Before First Deploy |
| :--- | :--- | :--- | :--- |
| `env.AI` (`[ai]` binding) | `cloudflare-worker/wrangler.toml` | Future `/v1/proxy/image` adapter (currently disabled `501`) | **Bound** (endpoint disabled in `src/index.ts`) |
| `USER_QUOTA_DO`, `REPLAY_GUARD_DO`, `PROVIDER_CIRCUIT_DO` | `cloudflare-worker/wrangler.toml` (`v1` → `v2` → `v3`) | Quotas, replay guard, circuit breaker | **Configured** |
| `IP_BURST_LIMITER`, `UID_BURST_LIMITER` | `cloudflare-worker/wrangler.toml` | IP & UID burst protection | **Configured** |
| `EXA_API_KEY` | Cloudflare Worker Secret | `/v1/proxy/search` primary provider | **Missing** (set via `wrangler secret put EXA_API_KEY`) |
| `TAVILY_API_KEY` | Cloudflare Worker Secret | `/v1/proxy/search` fallback provider | **Missing** (optional/recommended; `wrangler secret put TAVILY_API_KEY`) |
| `WIKIMEDIA_USER_AGENT` | Cloudflare Worker Secret | `/v1/proxy/image-search` Wikimedia Commons API | **Missing** (required; `wrangler secret put WIKIMEDIA_USER_AGENT`) |
| `ALPHA_WORKER_BASE_URL` | Android build env / AI Studio Secrets | Connecting Android APK to deployed Worker URL | **Blank until Worker URL exists** |

> If `EXA_API_KEY` and `TAVILY_API_KEY` are both absent, `/v1/proxy/search` returns `501 unconfigured`. If `WIKIMEDIA_USER_AGENT` is absent, `/v1/proxy/image-search` returns `501 unconfigured`.

## Verification Commands (Local)

Run from the repository root (works cleanly on all environments) or inside `cloudflare-worker/`:

```bash
npm --prefix cloudflare-worker run typecheck
npm --prefix cloudflare-worker test
npx --prefix cloudflare-worker wrangler deploy --config cloudflare-worker/wrangler.toml --dry-run
```

*(Note: local Node tests use `node:sqlite` + Web Crypto; real Cloudflare `workerd` runtime behavior, alarms, and DO migrations are verified once deployed to Cloudflare.)*

## Mobile-Friendly First Deployment Guide

Run these commands once ready to deploy (requires explicit approval):

**1. Log in to Cloudflare**
```bash
cd cloudflare-worker
npx wrangler login
```

**2. Set Worker Secrets (never commit keys)**
```bash
npx wrangler secret put EXA_API_KEY
npx wrangler secret put TAVILY_API_KEY
npx wrangler secret put WIKIMEDIA_USER_AGENT
```
*For `WIKIMEDIA_USER_AGENT`, enter a descriptive string such as:*
`AlphaAI/1.0 (https://alpha-ai.example; your-contact@email.com)`

*No secret is needed for Workers AI FLUX.1 Schnell (`env.AI` works automatically on Workers Free).*

**3. Deploy Worker & SQLite Durable Objects**
```bash
npx wrangler deploy
```
Copy the printed URL (for example: `https://alpha-ai-worker-skeleton.<your-subdomain>.workers.dev`).

**4. Check Worker Health**
```bash
curl https://alpha-ai-worker-skeleton.<your-subdomain>.workers.dev/health
```
Expected: HTTP `200` JSON with `"status":"ok"`.

**5. Connect Android App**
1. Set `ALPHA_WORKER_BASE_URL` in AI Studio **Secrets** (no trailing `/`, HTTPS only).
2. Confirm Firebase Console **App Check** is enabled for Android App ID `1:357860242935:android:85d849c1c9b82c4a706af2` (reCAPTCHA Enterprise for release builds; register debug token if testing a debug build) so limited-use `jti` tokens are issued.
3. Build the Android APK after `ALPHA_WORKER_BASE_URL` is configured.
