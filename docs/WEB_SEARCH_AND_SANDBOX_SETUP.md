# Alpha AI — Zero-Configuration Services & Optional Sandbox Architecture

Alpha AI is designed to work **out of the box with zero manual API keys or `.env` configuration**:

## Zero-Configuration Built-In Services
- **Gemini AI & Multimodal Vision/Audio**: Powered by Firebase AI Logic (`Firebase.ai`) and Firebase App Check via `app/google-services.json`. No Gemini API key is required.
- **Google Sign-In & Cloud Memory Sync**: Powered by Jetpack Credential Manager (`default_web_client_id`), Firebase Auth, and Cloud Firestore (`firestore.rules` deployed) with offline Room persistence.
- **Live Web Search (`RealTimeSearchService.kt`)**: Uses free, keyless public HTTPS endpoints (**Google News RSS**, **Wikipedia Search API**, and **Hacker News Algolia API**) returning real article titles, URLs, snippets, and timestamps without fabrication.
- **Live Weather & World Time**: Powered by **Open-Meteo** (keyless) and Android IANA time zones (`TimeService.kt`).

---

## Optional Self-Hosted Code Sandbox (`sandbox-server/`)
Because arbitrary untrusted code should not be executed dynamically inside an Android APK (and public Piston became whitelist-only), remote code execution is **disabled by default** in the standalone zero-configuration APK.

If you ever choose to host your own isolated container runner on a Docker-capable host (for example using `sandbox-server/Dockerfile` and `sandbox-server/render.yaml`), configure `SANDBOX_AUTH_TOKEN` on that server and wire its HTTPS `/execute` URL into `SecureCodeSandboxService.kt`.
