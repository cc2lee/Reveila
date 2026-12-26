# Reveila-Suite — Platform Architecture & Project Structure

## 1. Monorepo Module Map

Reveila-Suite is a **cloud-ready, dynamic Business OS** built on **Kotlin Multiplatform (KMP) + Ktor (default host) / optional Spring Boot Enterprise shell** that runs identically in the cloud, on-premises, on desktop workstations, and on mobile edge devices. Rather than acting as a simple agentic orchestrator, it embeds an **Integrated Multi-Model AI Intelligence Hub** (with smart performance-cost auto-routing across local and cloud models) alongside an **Open Community Plugin Pool & Software Marketplace** ([ADR-0028](../ADR/0028%20Community%20Plugin%20Pool%20and%20Sovereign%20Distribution.md)). All legacy frontend experiments (`web/vue-project` and `apps/expo`) have been retired in favor of **Aegin**, the unified Compose Multiplatform application.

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
├── server/
│   ├── core/          # Spring-free shared JVM server core (ServerApiHandlers, JdbcDataStore, PgVectorStore)
│   └── ktor/          # DEFAULT lightweight Ktor server host (reveila-server-ktor.jar, bundled Aegin WasmJS UI)
├── spring/
│   └── core/          # Optional Enterprise Spring Boot Security shell (SAML 2.0 / OIDC / AD-LDAP); opt-in via server.host=spring
├── android/           # Legacy Android bridge module (retired; Aegin is the standard)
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

## 5. Integrated AI Intelligence Hub & Open Plugin Marketplace

- **Integrated Multi-Model AI Intelligence Hub (`reveila:ext`)**: Combines `TaskCapabilityRouter` + `AutoModelRouter` to automatically select the best performance-cost AI model per task (from \$0 local GGUF models to fast low-cost cloud tiers and frontier reasoning/multimodal specialists) based on capability floor, token pricing, live latency, and health.
- **Open Community Plugin Pool (`PluginProvisioner`)**: Supports two complementary modes ([ADR-0028](../ADR/0028%20Community%20Plugin%20Pool%20and%20Sovereign%20Distribution.md)):
  - **Public Open Marketplace**: Solo developers publish JVM/MCP plugins to a shared `catalog.json` (`plugin.pool.url`); instance owners shop and hot-install selected plugins with SHA-256 verification and forced local `global-perimeter.json` enforcement.
  - **Enterprise Cluster Automated Upgrades**: Cluster Leads (Spring `ClusterController` or `DesktopClusterHttpServer`) mirror artifacts at `/api/cluster/plugins/*`, assign plugins by target (`ALL`, `ROLE:*`, `POWER:*`, `NODE:*`), and broadcast `reveila_plugin_updates` pulses for zero-restart automated upgrades across member nodes.
