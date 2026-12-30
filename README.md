<p align="center">
  <img src="docs/assets/banner.svg" alt="Mobile Agent Banner" width="100%" />
</p>

<p align="center">
  <strong>English</strong> | <a href="README_zh.md">简体中文</a>
</p>

<p align="center">
  <a href="https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml">
    <img src="https://github.com/buguoshixc/mobile-agent/actions/workflows/ci.yml/badge.svg" alt="CI Status" />
  </a>
  <a href="https://github.com/buguoshixc/mobile-agent/releases/latest">
    <img src="https://img.shields.io/github/v/release/buguoshixc/mobile-agent?label=Download%20APK&color=1A56DB&logo=android&logoColor=white" alt="Download Latest Signed APK" />
  </a>
  <img src="https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-3DDC84?logo=android&logoColor=white" alt="Android 11+" />
  <img src="https://img.shields.io/badge/Protocol-MCP%20(HTTP%20%2B%20SSE)-0F766E" alt="MCP Protocol" />
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.1" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg" alt="Apache 2.0 License" />
  </a>
</p>

<p align="center">
  <strong>A pure on-device hybrid Android AI Agent (BYOK)</strong> that executes tasks through <strong>remote MCP tools first</strong>, and seamlessly falls back to <strong>cross-app GUI automation</strong> when interacting with closed apps that expose no APIs.
</p>

---

## Why Mobile Agent?

Most phone-automation agents either depend on a heavy PC/cloud relay server or blindly tap pixels for everything. **Mobile Agent** runs its entire ReAct orchestration loop directly inside an Android `ForegroundService` with zero mandatory backend:

| Capability | How Mobile Agent Works |
| :--- | :--- |
| **Pure On-Device Brain (BYOK)** | Runs locally on Android 11+ (`minSdk = 30`, `targetSdk = 35`). Your API keys & MCP auth headers stay on-device encrypted via **Android Keystore (AES-256-GCM)** — never proxied through a third-party backend. |
| **MCP-First + GUI Fallback** | Speaks native remote **MCP** (**Streamable HTTP + `Mcp-Session-Id`** with automatic **Legacy HTTP + SSE** fallback) for fast, deterministic API calls, and falls back to `device.*` GUI automation only when a task requires operating closed mobile apps. |
| **Accessibility + Shizuku & Headless Virtual Display** | Works out of the box with Android **AccessibilityService**, and optionally switches to **Shizuku UserService** with an isolated **Headless Virtual Display** mode (keep using your main screen undisturbed, live floating mini-preview, 1-tap handoff to main screen on login/payment, and automatic graceful fallback if restricted by OEM ROMs). |
| **Structured Skills & Parameterized Zero-Token Macros** | Package reusable workflows as **Skills** (on-demand trigger/package injection, 1-tap JSON & Markdown import/export) and solidify completed Traces into parameterized **MacroPlans** (`{{query}}` variables) — run via parameter dialog or inline chat arguments (e.g. `Search Meituan Matcha`) at zero LLM token cost with full `SafetyGuard` protection and seamless LLM handoff on UI divergence. |
| **Bidirectional MCP (LAN + USB `adb forward` + Resources)** | Beyond calling remote MCP servers, optionally enable the embedded Ktor **Phone MCP Server (`/mcp`)** in **LAN Wi-Fi** or zero-LAN-exposure **USB loopback (`127.0.0.1` + `adb forward`)** mode, protected by Keystore-backed Bearer Token auth, `Origin`/`Host` DNS-rebinding defense, optional mDNS/NSD discovery, read-only **MCP Resources** (`mobile://screen/current`, `mobile://apps/installed`, `mobile://skills/catalog`), real-time remote call audit log, and on-device `SafetyGuard` approval. |
| **Context Compaction, Reasoning Stream & Loop Guard** | Built-in 4-stage `ContextWindowCompactor` (historical UI-tree folding, rolling image pruning, oversized tool output truncation, atomic-turn sliding window) plus zero-token on-device `device.scroll_to_text` cuts long-run token usage dramatically; supports live collapsible thinking streams for DeepSeek-R1, Gemini (including Gemini 2.5/3 `thoughtSignature` round-trip), and Claude, cached prompt token accounting, `Retry-After` backoff, and multi-signal loop detection (static stall + A-B-A-B oscillation + repeated tool calls). |
| **Android OS Deep Integration** | Toggle the floating ball from anywhere via an Android **Quick Settings Tile**, share links/text directly from any app via the **Android Share Sheet (`ACTION_SEND`)**, launch via home-screen **App Shortcuts**, and export any conversation as privacy-sanitized **Markdown** (`ChatSessionExporter`). |
| **Hybrid UI Tree + Set-of-Mark (SoM)** | Starts with a compact pruned UI tree (low latency, minimal tokens). Automatically upgrades to numbered **SoM annotated screenshots** on WebView/Flutter screens, missing nodes, or stuck-loop detection, with rolling image history trimming. |
| **Tiered Safety & HITL Takeover** | Intercepts high-risk actions (payments, checkout, messaging, deletion, destructive MCP tools) with interactive approval cards; automatically pauses on `FLAG_SECURE` screens, password fields, or OTP/captcha flows and resumes cleanly after human takeover. |
| **Sanitized Trace Inspector** | Full step-by-step replay of LLM thoughts, formatted MCP JSON payloads, filterable UI trees, pinch-to-zoom SoM screenshots, token/latency metrics, and one-tap **auto-redacted JSON log export** (`TraceSanitizer`). |
| **1-Tap Provider & GUI Presets** | Built-in templates for OpenAI, Gemini, Claude, OpenRouter, DeepSeek, SiliconFlow, Zhipu GLM / AutoGLM-Phone, Qwen-VL, and UI-TARS — just paste your API key and test connectivity immediately. |

---

## 5-Minute Quick Start

1. **Install the Signed APK**  
   Download the latest signed `mobile-agent-v*.apk` directly from [**GitHub Releases**](https://github.com/buguoshixc/mobile-agent/releases/latest) (SHA-256 checksums included in `SHA256SUMS.txt`) and install it on any **Android 11+** device.
2. **Pick a Model Preset (`Models` Tab)**  
   Tap any built-in preset (**OpenAI**, **Gemini Native**, **Claude Native**, **OpenRouter**, **DeepSeek**, **SiliconFlow**, **Zhipu GLM / AutoGLM-Phone**, **Qwen-VL**, or **UI-TARS**), paste your API key, tap **Test Connection**, and save.  
   - *Single-model setup*: Pick any multimodal model (e.g. `gemini-2.5-flash`, `gpt-4o`, `claude-sonnet-4`) as your default Planner.  
   - *Dual-model setup*: Pair a fast tool-calling **Planner** (e.g. DeepSeek / Claude / GPT) with a dedicated **GUI Vision** model (e.g. AutoGLM-Phone / Qwen-VL / UI-TARS).
3. **Connect Remote MCP Servers (`MCP` Tab, Optional)**  
   Add any Streamable HTTP or Legacy SSE MCP server, refresh discovered tools, and configure per-tool confirmation overrides (*Always Allow* / *Always Ask*).
4. **Complete Permissions & Keep-Alive Check (`Automation` Tab)**  
   Enable **Accessibility Service** (or bind **Shizuku**), grant **Notification** & **Overlay** permissions, whitelist battery optimization, and follow the built-in **OEM ROM Keep-Alive Guide** (HyperOS/MIUI, HarmonyOS/MagicOS, ColorOS, OriginOS, Flyme, One UI).
5. **Run From Anywhere**  
   Tap the edge-docked **floating ball** from any app to type or hold-to-speak (or **long-press the ball** for instant voice capture), watch progress on the compact live status pill, approve/take over sensitive steps in place, and inspect full execution traces afterward.

---

## Built-in Model Provider & GUI-Specialist Presets

Mobile Agent ships with one-tap configuration presets covering both general multimodal providers and GUI-grounding vision specialists:

| Category | Preset | Protocol | Recommended Model ID | Recommended Role |
| :--- | :--- | :--- | :--- | :--- |
| General | **OpenAI** | OpenAI-Compatible | `gpt-4o` / `gpt-4.1` | Planner + Vision |
| General | **Google Gemini (Native)** | Gemini Native | `gemini-2.5-flash` / `gemini-2.5-pro` | Planner + Vision (+ ASR reuse) |
| General | **Anthropic Claude (Native)** | Anthropic Native | `claude-sonnet-4-20250514` | Planner + Vision |
| General | **OpenRouter** | OpenAI-Compatible | `anthropic/claude-sonnet-4` | Planner + Vision |
| General | **DeepSeek** | OpenAI-Compatible | `deepseek-chat` / `deepseek-reasoner` | Planner (pair with Vision) |
| General | **SiliconFlow** | OpenAI-Compatible | `Qwen/Qwen2.5-VL-72B-Instruct` | Planner + Vision |
| General | **Zhipu GLM** | OpenAI-Compatible | `glm-4.5v` | Planner + Vision |
| GUI Specialist | **Zhipu AutoGLM-Phone** | OpenAI-Compatible | `autoglm-phone` | Independent Vision |
| GUI Specialist | **Qwen-VL (DashScope)** | OpenAI-Compatible | `qwen-vl-max-latest` / `qwen2.5-vl-72b-instruct` | Independent Vision |
| GUI Specialist | **UI-TARS** | OpenAI-Compatible | `doubao-1-5-ui-tars-250428` / self-hosted vLLM | Independent Vision |

> **GUI Vision Coordinate Compatibility (`[0, 1000]`)**: All coordinate-based device tools (`device.click_point`, `device.long_press`, `device.swipe`) use a unified integer normalized coordinate space **`[0, 1000]`** (`(0, 0)` top-left, `(1000, 1000)` bottom-right) mapped via `SomCoordinateMapper`. Whenever Set-of-Mark (SoM) badges are attached, the orchestrator instructs the model to prefer exact `device.click_node(node_id=...)` clicks and fall back to `[0, 1000]` points only for unannotated regions.

---

## Real-Device Showcase

> Sanitized real-device screenshots & demo GIFs are managed under [`docs/assets/screenshots/`](docs/assets/screenshots/README.md). Contributions of sanitized recordings across different Android ROMs are welcome!

| Floating Overlay & Voice | 1-Tap Model Presets | SoM & HITL Approval | Trace Inspector & Export |
| :---: | :---: | :---: | :---: |
| *Coming soon — see [capture guide](docs/assets/screenshots/README.md)* | *Coming soon — see [capture guide](docs/assets/screenshots/README.md)* | *Coming soon — see [capture guide](docs/assets/screenshots/README.md)* | *Coming soon — see [capture guide](docs/assets/screenshots/README.md)* |

---

## Key Features & Milestones

- [x] **Milestone 1**: On-device ReAct brain, multi-provider LLM router (OpenAI-Compatible / Gemini Native / Anthropic Native), remote MCP client (Streamable HTTP + Legacy SSE), Room persistence, and Compose Material 3 UI.
- [x] **Milestone 2**: Cross-app GUI automation (AccessibilityService + Shizuku UserService), hybrid UI tree + SoM perception, live overlay status pill, high-risk approval guardrails, and HITL takeover recovery.
- [x] **Milestone 3**: Tri-state floating ball & quick overlay, dual-mode `VoiceInputEngine` (Android `SpeechRecognizer` + OpenAI Whisper / Gemini ASR), enhanced Trace Inspector with auto-redacted export, on-demand memory injection (`<user_preferences>` & `<app_hints>`), and OEM ROM keep-alive checklist.
- [x] **v0.1.1 Open-Source Polish**: Signed GitHub Release APKs, 1-tap provider & GUI-specialist model presets with in-dialog connectivity testing, bilingual documentation, and visual branding.
- [x] **v0.2.0 Core Differentiation**: Shizuku Headless Virtual Display mode (live overlay mini-preview, 1-tap main-screen takeover handoff, graceful fallback), structured Skills & Trace-to-Macro zero-token replay (`MacroReplayEngine` with seamless LLM handoff), and optional LAN Phone MCP Server (embedded Ktor Streamable HTTP + Keystore Bearer auth + NSD + local safety approval).
- [x] **v0.3.0 Production Efficiency, Security & UX**: 4-stage `ContextWindowCompactor` & tri-provider collapsible reasoning stream (DeepSeek-R1 / Gemini / Claude) with gateway resilience, parameterized zero-token macros (auto-extracted template slots, inline trigger args, parameter dialog), `UrlSafetyPolicy`-guarded `device.open_url` deep-link navigation (with Shizuku virtual-display routing), Phone MCP Server `Origin`/`Host` DNS-rebinding defense & USB `adb forward` loopback mode, chat message quick actions/session search, and local execution & token analytics dashboard.
- [x] **v0.4.0 Hardened Autonomy, MCP Resources & OS Integration**: Non-bypassable `SafetyDecision.BLOCKED` hard-denial for dangerous URL schemes, upgraded `StuckDetector` (A-B-A-B oscillation & repeated tool-call loop detection), zero-token on-device `device.scroll_to_text` primitive with macro extraction & replay, Gemini 2.5/3 `thoughtSignature` multi-turn round-trip & tri-provider prompt-cache token accounting, Phone MCP Server v2 (`resources/list`, `resources/read` & live remote audit trail), Android Quick Settings Tile (`TileService`), Share Sheet (`ACTION_SEND`) intake, Launcher App Shortcuts, and sanitized Chat Markdown export.

For the full state machine and system architecture, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Architecture & Module Layout

```text
mobile-agent/
├── docs/
│   ├── ARCHITECTURE.md      # Full architecture & ReAct/HITL state machine
│   └── assets/              # Vector logo/banner & real-device screenshot directory
├── app/                     # Android entry, 5-tab Compose UI, tri-state overlay, voice engine, ROM guide, DI
├── automation/              # DeviceController (Accessibility + Shizuku), UI tree pruner & SoM renderer
└── core/
    ├── model/               # Pure Kotlin domain models, ModelPresetCatalog, SomCoordinateMapper, TraceSanitizer
    ├── llm/                 # Multi-provider LLM clients, LlmRouter, ModelPresetSupport, WAV/ASR clients
    ├── mcp/                 # Remote MCP client (Streamable HTTP & Legacy HTTP+SSE)
    ├── safety/              # High-risk semantic guardrails & human takeover triggers
    ├── agent/               # ReAct orchestrator, ToolRegistry, image trimmer, stuck detector, MemoryPromptInjector
    └── data/                # Room database, Android Keystore AES-256-GCM secret storage & repositories
```

**Tech Stack**: Kotlin 2.1 · Jetpack Compose (Material 3) · Coroutines / Flow · Room · Ktor 3 · Koin 4 · Shizuku

---

## Building From Source

Requirements: **JDK 17** and **Android SDK (API 35)**. Set `sdk.dir` in your local untracked `local.properties`, then run:

```bash
# Run all module unit tests
./gradlew test

# Run Android Lint
./gradlew :app:lintDebug

# Build Debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleDebug

# Build Release APK (R8 minification + resource shrinking)
./gradlew :app:assembleRelease
```

*(On Windows PowerShell, use `.\gradlew.bat` instead of `./gradlew`.)*

### Release Signing & Automated CI Releases

- **Local signing (optional)**: Provide `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` via environment variables (or untracked `local.properties` keys `release.storeFile`, `release.storePassword`, `release.keyAlias`, `release.keyPassword`). Never commit any `.jks`/`.keystore` file or plaintext password.
- **GitHub Actions Release**: Pushing a `v*` tag triggers [`.github/workflows/release.yml`](.github/workflows/release.yml), which runs the full test suite, signs the Release APK when repository secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) are configured, generates `SHA256SUMS.txt`, and publishes the signed `mobile-agent-v*.apk` to GitHub Releases.

---

## Contributing, Privacy & License

- **Contributing**: Issues and Pull Requests are very welcome! See [CONTRIBUTING.md](CONTRIBUTING.md) for development setup, module boundaries, and commit conventions.
- **Security & Privacy**: See [SECURITY.md](SECURITY.md) for the BYOK local encryption model, permission boundaries, and vulnerability disclosure process.
  - All API keys, MCP tokens, chat history, memories, and SoM screenshots stay strictly on your device (credentials encrypted via Android Keystore AES-256-GCM).
  - Exported troubleshooting traces automatically pass through `TraceSanitizer` to strip keys, Bearer tokens, passwords, OTPs, phone numbers, emails, IDs/card numbers, and absolute filesystem paths.
- **License**: Released under the [Apache License 2.0](LICENSE).
