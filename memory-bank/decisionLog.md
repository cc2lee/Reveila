# Decision Log

## 2026-11-22 — JSON-Driven Multi-Brand App Theme Configuration (KMP)
- **Context:** Manufacturing enterprise white-label apps at speed and scale requires aligning app visuals (backgrounds, pill buttons in enabled/selected/disabled states, fonts, and text/brand colors) to each customer's corporate standards without editing UI code.
- **Decision:** Store theme presets and light/dark palettes in a shared Compose Multiplatform resource (`composeResources/files/app_theme.json`), parsed via `kotlinx.serialization` with safe fallback defaults (`AeginThemeConfigLoader`), exposed via `LocalAeginTheme` + `LocalAeginColors` + Material 3 `ColorScheme`/`Typography`, and consumed by reusable components such as `AeginPillButton`.
- **Reference:** `memory-bank/Development/UI Theme & Adaptive Layout Guide.md`

## 2026-11-23 — Unified Cluster Deployment Architecture (Companion, Home Lab, Cloud VM & Enterprise)
- **Context:** Mobile–desktop companion pairing, home Wi-Fi AI labs (GPU towers / Mac Minis), rented personal cloud VMs, and enterprise server fleets all share the same underlying leader/worker/edge coordination problem.
- **Decision:** Unify all topologies under one Cluster Runtime protocol with two independent axes: `app.edition` (`individual` | `enterprise`) for governance/feature policy and `node.runtime` (`mobile` | `desktop` | `server`) for host packaging (lightweight embedded `DesktopClusterHttpServer` on Desktop vs. Spring Boot / Docker for Internet-facing headless servers). Keep `system.standalone=true` as the safe unpaired default.
- **Reference:** `memory-bank/Architecture/Unified Cluster Deployment Architecture.md`

## 2026-11-30 — Adaptive KMP UI, System-Browser CDP, Cluster Patch Server & Legacy Frontend Removal
- **Context:** Single-column mobile UI stretched poorly on Desktop; bundling Chromium (KCEF) created ~150 MB bloat and ongoing CVE patching liability; legacy `web/vue-project` and `apps/expo` duplicated Aegin UI; clusters needed sovereign LAN patch delivery.
- **Decision:**
  1. Adopt width-driven `AeginWindowSizeClass` (`COMPACT` / `MEDIUM` rail / `EXPANDED` permanent drawer + bounded readable widths) in `commonMain`.
  2. Use OS-installed Chrome/Edge via pure-JVM CDP (`HeadlessChromiumDriver`) with live screenshots, isolated profile, and visible takeover (closing the window auto-returns control to AI) — zero Chromium patching burden.
  3. Remove `web/vue-project` and `apps/expo`; package Aegin WasmJS into `spring:core` (`classpath:/static/`) and support `<systemHome>/web-ui/` on `DesktopClusterHttpServer`.
  4. Turn `DesktopClusterHttpServer` into a signed LAN Patch Server (`Ed25519` manifest + `SHA-256` streaming artifacts).
- **Reference:** `memory-bank/ADR/0027 Adaptive Multi-Platform UI, Live Browser & Cluster Patch Server.md`

## 2026-12-09 — Decoupled Ktor Default Server & Optional Spring Boot Enterprise Security Shell
- **Context:** Running Reveila inside Spring Boot introduced dual IoC containers, fat-JAR bloat, and redundant layers (JPA for 6 tables, unused `:spring:admin`, AOP stubs), with only Spring Security (multi-tenant SAML 2.0 / OIDC / AD-LDAP) carrying irreplaceable enterprise weight.
- **Decision:** Extract all shared server logic (`ServerApiHandlers`, `ServerLocalModelManager`, `PgVectorStore`, HikariCP `JdbcDataStore`, `ClusterBridgeService`, `ReveilaServerRuntime`) into a 100% Spring-free `:server:core` module; introduce `:server:ktor` (`reveila-server-ktor.jar`) as the default lightweight server host; remove `:spring:admin` and AOP stubs; slim `:spring:core` (`reveila-server-spring.jar`) into an optional Enterprise Security shell selectable via `server.host=ktor|spring` in `reveila.properties` (or `REVEILA_HOST`).
- **Reference:** `memory-bank/ADR/0029 Decoupled Ktor Default Server and Optional Spring Boot Enterprise Shell.md`

## 2026-12-09 — Self-Improving Plugin Forge (AI Self-Programming & Hot-Loading)
- **Context:** Reveila's hot-loadable plugin architecture and Aegin's natural-language interface can be combined so ordinary users (or AI detecting a capability gap) can extend Reveila infinitely without external build tools.
- **Decision:** Implemented a 6-gate guarded Plugin Forge (`PluginForgePolicy`, `PluginCodeAuditor`, in-process JDK `PlatformPluginCompiler`, `PluginForgeService`, `PluginForgeTool`, `Reveila.hotLoadLocalPlugin`, `/api/forge/**` REST endpoints, and Aegin `PluginForgeSettingsCard`), disabled by default via `ai.self.improve.enabled=false` and `ai.self.improve.mode=USER_APPROVAL` in `reveila.properties`.
- **Reference:** `memory-bank/ADR/0030 Self-Improving Plugin Forge.md`

## 2026-12-09 — Two-Tier Lazy Tool Discovery (`get_tools_for` Meta-Tool)
- **Context:** As Reveila's public plugin/tool pool and AI-forged plugins grow to hundreds or thousands of tools, injecting all tool schemas upfront bloats prompts and degrades tool selection.
- **Decision:** Keep initial AI context bounded to a configurable core pinned set (`ai.tools.core.pinned`) plus a meta-discovery tool `get_tools_for(task, category, limit)` (`ToolDiscoveryTool`) that performs hybrid semantic (`DynamicToolProvider`) + keyword (`MetadataRegistry`) retrieval, dynamically hydrates matched tools into the active `AgentSession` for subsequent turns, and guides the AI to `plugin_forge(action='howto')` when no tool matches and self-improvement is enabled.
- **Reference:** `memory-bank/ADR/0017 Tool RAG.md`, `memory-bank/ADR/0030 Self-Improving Plugin Forge.md`

## 2026-12-09 — Hybrid Declarative / Interpreted Task Execution (`DECLARATIVE` & `HYBRID`)
- **Context:** Prompt-only recurring tasks incur LLM token cost on every run and can vary across executions, while Mobile Standalone cannot compile Java plugins.
- **Decision:** Extended `tasks/*.json` with optional `executionMode` (`AI_INTERPRETED` | `DECLARATIVE` | `HYBRID`) and `steps[]` executed by a pure-Kotlin KMP `DeclarativeTaskInterpreter` (`set`, `template`, `regex_extract/replace`, `json_extract`, `csv_parse`, `math`, `condition` short-circuiting, `http_get`, `call_tool`, and `HYBRID`-only `llm_step`), wired into `AutonomousAgent` and `TaskSchedulerTool` (`create_task` + `set_steps`/`crystallize`). Runs 100% offline across Android, iOS, Desktop, and Server with zero LLM cost for deterministic steps.
- **Reference:** `reveila/ext/src/commonMain/kotlin/com/reveila/ai/DeclarativeTaskInterpreter.kt`

## 2026-12-10 — Self-Healing Runtime (`SelfHealingService` & 1-Tap Hot-Patch)
- **Context:** Forged plugins and recurring declarative tasks can break when upstream APIs or data shapes change; ordinary users need autonomous diagnosis and safe recovery without debugging stack traces.
- **Decision:** Implemented `SelfHealingService`, `SelfHealingTool` (`self_heal`), automatic error reporting from `AutonomousAgent`, `/api/heal/**` endpoints on Ktor and Spring servers, and `SelfHealingSettingsCard` in Aegin with `ai.self.heal.enabled=false` and `ai.self.heal.mode=USER_APPROVAL` safe defaults. Every Java patch is verified through `PluginForgeService` and every task patch is dry-run verified through `DeclarativeTaskInterpreter` before 1-tap hot-patching.
- **Reference:** `memory-bank/ADR/0031 Self-Healing Runtime.md`



## 2026-12-25 — Memory Bank Rationalization & ADR Supersession Audit
- **Context:** A read-only audit of `memory-bank/` found superseded/overlapping ADRs, obsolete early specs, and stale index/path references.
- **Decision:** Marked superseded ADRs in place (preserving numbering 0001-0031): 0004 -> 0001/0013; 0005 -> 0001/0013; 0006 -> 0001; 0008 -> 0021/0027; 0009 -> 0001/0024; 0010 -> 0026/0028; 0012 -> 0028; 0014 -> 0023; 0015 -> 0021/0027; 0018 -> 0027; 0019 -> 0023; 0020 -> 0021/0027. Moved obsolete early specs (Agency Perimeter, Agentic AI Showroom, Flight Recorder) to `memory-bank/Archive/` and removed the empty `Technical Specifications/` folder. Fixed README ADR range/links, `App Theme Configuration.md` path references, and ADR 0016/0019 internal numbering.
- **Reference:** `memory-bank/README.md`, `memory-bank/decisionLog.md`
