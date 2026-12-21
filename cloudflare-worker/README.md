# Alpha AI — Cloudflare Worker (Phase E.1: Secure Proxy Foundation)

Local-only Cloudflare Worker for **Alpha AI (Phase 7C, Phase E.1)**. No upstream APIs are connected or active.

## Implemented Endpoints & Request Pipeline
- `GET /health` → Public HTTP `200` JSON liveness response (`no-store`, `nosniff`, no permissive CORS, no secrets). Non-`GET` returns `405` (`Allow: GET`).
- `POST /refund-debit` → **Not exposed** on the public Worker router (returns `404`). Internal to `UserQuotaDO` only.
- `/v1/proxy/*` executes strict ordered protection:
  1. **Request Guards (`src/rate-limit.ts`)**: `POST`-only (`405`), explicit `Origin` policy (`403` on unexpected browser origins), `Content-Type: application/json` (`415`), `Content-Length` + streaming byte cap `<= 8192` bytes (`413` / `400`), valid UTF-8 plain JSON object (`400`).
  2. **Pre-Auth IP Burst Limiter (`IP_BURST_LIMITER`)**: Extracts `CF-Connecting-IP` only. Fails closed (`403` / `503` / `429`).
  3. **Firebase Authentication Verification (`src/firebase-auth.ts`)**: Verifies `Authorization: Bearer <Firebase ID Token>` (`401` / `503`).
  4. **Firebase App Check Verification (`src/app-check.ts`)**: Verifies `X-Firebase-AppCheck` (`403` / `503`) and returns optional verified `jti` on `VerifiedAppCheckContext`.
  5. **Post-Auth UID Burst Limiter (`UID_BURST_LIMITER`)**: Keyed strictly by verified Firebase UID (`429` / `503`).
  6. **Explicit Field Allowlisting (`src/proxy-contract.ts`)**: Runs **before** quota debit and upstream dispatch; rejects any unexpected field (including client-supplied `uid`, `ip`, `quota`, `debitId`, `endpoint`, `__proto__`, etc.), invalid types, control characters, and oversized strings with `400 invalid_request`:
     - `/v1/proxy/search`: `{ query: string (1..500), maxResults?: int (1..10) }`
     - `/v1/proxy/image`: `{ prompt: string (1..1000), aspectRatio?: "1:1" | "16:9" | "9:16" | "4:3" | "3:4" }`
  7. **Atomic Daily Quota Debit (`src/user-quota-do.ts` / `UserQuotaDO`)**: Uses an opaque CSPRNG server-generated `debitId` (`dbt_<24 random bytes base64url>`), UID-isolated SQLite `transactionSync`, daily UTC quotas (`search: 20`, `image: 5`), bounded `LIMIT 200` cleanup alarms, and Worker-local hashed `jti` replay tracking on `/v1/proxy/image`.
  8. **Temporary `501` Stub**: Returns `501` with `X-Alpha-Remaining-Quota` (never exposes `debitId`, UID, IP, tokens, or secrets).

## Upstream Failure & Refund Policy (`src/proxy-contract.ts`, `refundDailyQuota`)
- **Eligible for single idempotent refund (`shouldRefund: true`):**
  - Confirmed pre-dispatch network failure (`network_error_before_dispatch`).
  - Confirmed non-timeout upstream server errors (`HTTP 500`, `502`, `503`).
- **NOT auto-refunded (`shouldRefund: false`):**
  - Upstream success (`success`).
  - Client errors (`HTTP 4xx`).
  - Ambiguous timeouts (`timeout`, `HTTP 504`) and unknown outcomes (`unknown`) — avoids assuming unverified provider billing/refund behavior or enabling unlimited free retries.
- **Refund Security (`refundDailyQuota`):** Server-side helper validating HTTP status and JSON structure, strictly UID-isolated, endpoint/date-matched, idempotent (`alreadyRefunded: true` on repeats), and fail-closed (`503` on storage exceptions or malformed DO responses).
- **Replay Note:** Local `jti` tracking on `/v1/proxy/image` is optional (missing `jti` provides no replay protection), per-UID, and **not** equivalent to Google's `verifyAppCheckToken` (`consume: true`).

## Pending Tooling
- `package.json` requires `"wrangler": "^4.36.0"` for `[[ratelimits]]`. `tsc --noEmit`, `wrangler` dry-run/`dev`, and live Cloudflare validation remain pending until dependencies and remote operations are explicitly approved.

## Local Tests (Node 22 Built-in Runner + `node:sqlite`)
```bash
cd cloudflare-worker
npm test
```
