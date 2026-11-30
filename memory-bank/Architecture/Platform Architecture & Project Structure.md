# Reveila-Suite — Platform Architecture & Project Structure

## 1. Monorepo Module Map

Reveila-Suite is a **Kotlin Multiplatform (KMP) + Spring Boot** sovereign AI platform. All legacy frontend experiments (`web/vue-project` and `apps/expo`) have been retired in favor of **Aegin**, the unified Compose Multiplatform application.

```text
Reveila-Suite/
├── reveila/
│   ├── core/          # KMP sovereign core runtime (DI, Proxy, Safety/Governance, DataService, Storage)
│   ├── ext/           # KMP agentic fabric, LLM providers, VirtualBrowser + LiveBrowserDriver,
│   │                  # WorkflowPlan, UserProfile, Terminal, FileDownloader, KnowledgeVault
│   └── rt/            # Standalone JVM runtime launcher
├── apps/
│   └── Aegin/         # Unified Compose Multiplatform UI (Android, Desktop, iOS, WasmJS)
│                      # Consumes bytecode-sliced reveila-core-slim.jar + reveila-ext
├── spring/
│   ├── core/          # Headless Spring Boot server + REST APIs + bundled Aegin WasmJS Web UI
│   └── admin/         # Spring Boot Admin server
├── android/           # Legacy Android bridge module
├── build-logic/       # Custom Gradle convention plugins & bytecode slicer (reveila-app-packager)
└── memory-bank/       # Organized architectural & developer documentation
```

## 2. Hexagonal & Multiplatform Design

- **Core Portability (`commonMain`)**: `reveila:core` and `reveila:ext` keep core domain logic, agentic orchestration, tool schemas, and parsers in `commonMain` with zero JVM-only third-party SDK dependencies.
- **Bytecode Slicing (`reveila-app-packager`)**: `apps:Aegin:sliceCapabilityJars` prunes unused capability classes so Aegin Desktop and Android APKs stay slim. Any `reveila:ext` helper used by `apps:Aegin` must remain reachable from `reveila:ext`.
- **Single UI Across 4 Targets**:
  - **Android**: Native Compose + `AndroidLiveBrowserDriver` (shared Chromium `WebView`) + `llama.cpp` JNI.
  - **Desktop (Windows/macOS/Linux)**: Compose Desktop + `HeadlessChromiumDriver` (system Chrome/Edge via CDP) + `DesktopClusterHttpServer` + local `llama-server`.
  - **Web (WasmJS)**: Compiled via `:apps:Aegin:wasmJsBrowserDistribution` and served directly at `/` by both `spring:core` (`classpath:/static/`) and `DesktopClusterHttpServer` (`<systemHome>/web-ui/`).
  - **iOS**: Static `AeginUI` framework target.

## 3. Adaptive Multi-Platform UI (Width-Driven)

Aegin adapts dynamically via `BoxWithConstraints` and `AeginWindowSizeClass` (`AeginAdaptiveLayout.kt`) rather than hardcoded platform checks:

| Size Class | Width | Navigation Chrome | Content Layout |
| :--- | :--- | :--- | :--- |
| **Compact** | `< 600.dp` | Full-screen mobile route flow | Single column |
| **Medium** | `600–839.dp` | Left Navigation Rail (`76.dp`) | Centered bounded content (`760–880.dp`) |
| **Expanded** | `>= 840.dp` | Permanent Side Drawer (`232.dp`) + Live Spaces switcher | Centered bounded panes + full-bleed backgrounds |

## 4. Cluster Lead & Signed Patch Server

See [Unified Cluster Deployment Architecture.md](./Unified%20Cluster%20Deployment%20Architecture.md) for topology details.

- **Cluster Lead (`DesktopClusterHttpServer`)** acts as both LAN AI compute/sync leader and **Local Patch Server / Mirror**:
  - `GET /api/cluster/updates/manifest` — Serves signed `AeginUpdateManifest` with LAN-rewritten download URLs (canonical Ed25519 signing payload excludes `downloadUrl`, preserving upstream Reveila signatures).
  - `GET /api/cluster/updates/files/{fileName}` — Token-authenticated, path-traversal-safe 64 KB streaming download with `X-Reveila-SHA256`.
  - `GET /` — Optionally serves staged Aegin WasmJS Web UI from `<systemHome>/web-ui/`.
- **Client Verification (`AeginUpdateClient`)**: Checks paired Cluster Lead first, falls back to upstream static hosting (GitHub Releases / R2 / S3), and enforces **Ed25519 signature + SHA-256 checksum** verification before accepting any artifact.
