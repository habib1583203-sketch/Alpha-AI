# Alpha AI — Live Web Search & Isolated Code Sandbox Setup

Alpha AI does **not** fabricate web search sources or fake code execution outputs. Both backends use explicit HTTPS configuration via **AI Studio Secrets** (or `.env` for local builds).

---

## 1. Live Web Search Backend (`RealTimeSearchService.kt`)

Set these keys in **AI Studio Secrets** (or `.env` at the project root before building):

| Variable | Description | Example |
|---|---|---|
| `WEB_SEARCH_PROVIDER` | Search provider ID | `google_cse`, `tavily`, `serper`, `brave`, or `searxng` |
| `WEB_SEARCH_API_KEY` | Provider API key (not needed for SearXNG) | `AIza...` / `tvly-...` |
| `WEB_SEARCH_CSE_ID` | Google Programmable Search Engine ID (only for `google_cse`) | `a1b2c3d4e5f6` |
| `WEB_SEARCH_BASE_URL` | Custom/self-hosted search URL (required for `searxng`) | `https://search.yourdomain.com` |

When unconfigured, Alpha AI informs the user honestly instead of inventing URLs or fallback answers.

---

## 2. Self-Hosted Isolated Code Sandbox (`SecureCodeSandboxService.kt`)

Public Piston (`https://emkc.org/api/v2/piston/execute`) became whitelist-only (HTTP 401). Alpha AI connects to your own authenticated HTTPS sandbox microservice (`sandbox-server/`).

### Secrets Configuration
| Variable | Description | Example |
|---|---|---|
| `CODE_SANDBOX_URL` | HTTPS endpoint (`POST /execute`) | `https://sandbox.yourdomain.com/execute` |
| `CODE_SANDBOX_TOKEN` | Bearer token matching `SANDBOX_AUTH_TOKEN` | `strong-random-secret` |

### Security Hardening Enforced by `sandbox-server/server.js`
- Spawns per-request ephemeral Docker containers (`--network=none`, `--read-only`, `--cap-drop=ALL`, `--security-opt=no-new-privileges`)
- Resource caps: `--cpus=0.5`, `--memory=128m`, `--pids-limit=64`
- Strict wall-clock timeout kill (`timeoutMs <= 10000`)
- Bearer token validation with constant-time compare
- Input length limit (`<= 32,768` bytes) and language allowlist (`python`, `javascript`, `typescript`, `c`, `cpp`, `java`, `kotlin`, `go`, `rust`, `ruby`, `php`, `sql`)
- Never runs arbitrary untrusted code inside the API server process or on the Android device.
