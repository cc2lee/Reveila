# ADR 0030: Self-Improving Plugin Forge (AI Self-Programming & Hot-Loading)

**Status:** Accepted  
**Date:** December 2026  
**Deciders:** Charles Lee (Founder & Chief Architect)

---

## 1. Context & Problem Statement

Reveila is a runtime fabric designed for infinite extensibility (hot-loadable plugins) and horizontal scalability (cluster architecture), while Aegin serves as its natural-language companion interface. Historically, creating a new Reveila plugin required a developer to write Java/Kotlin code, compile a JAR with Gradle, craft a plugin manifest JSON, and deploy it manually.

**Goal:** Empower any ordinary user—or Aegin autonomously when it detects a capability gap—to extend Reveila infinitely through natural language by synthesizing, security-auditing, compiling, smoke-testing, and hot-loading new Reveila plugins at runtime, without requiring external build tools (Gradle/Maven) and without compromising sovereign security.

---

## 2. Decision

Implement a **Six-Gate Guarded Plugin Forge** spanning `:reveila:core`, `:reveila:ext`, `:server:core` / `:server:ktor` / `:spring:core`, and `:apps:Aegin`:

### 2.1 Configuration Toggles (`reveila.properties` — Safe-by-Default)
```properties
ai.self.improve.enabled=false
ai.self.improve.mode=USER_APPROVAL          # USER_APPROVAL | AUTONOMOUS | PROMPT_ONLY
ai.self.improve.autonomous.need.enabled=false
ai.self.improve.max.compile.retries=3
ai.self.improve.max.plugins=50
ai.self.improve.cluster.publish=false
```

### 2.2 Six-Gate Sovereign Safety Pipeline
1. **Gate 1 — Policy & Toggle Enforcement (`PluginForgePolicy`):** Blocks all forging unless `ai.self.improve.enabled=true`; gates autonomous AI capability-gap triggers separately via `ai.self.improve.autonomous.need.enabled` and `mode`.
2. **Gate 2 — Contract & Manifest Synthesis:** Generates a strict Reveila plugin manifest (`exposeAsTool: true`, `hot-deploy: true`, `author: "AI-FORGE"`) and pure-Java source in package `com.reveila.forged`.
3. **Gate 3 — Static Security Audit (`PluginCodeAuditor`):** Scans source pre-compilation and blocks `Runtime.getRuntime()`, `ProcessBuilder`, `System.exit()`, `Unsafe`, `setAccessible(true)`, `MethodHandles.privateLookupIn`, `System.load/loadLibrary`, dynamic `URLClassLoader`/`defineClass`, nested script engines, uncontrolled file deletion, and perimeter-blocked network APIs.
4. **Gate 4 — In-Process JDK Compilation (`PlatformPluginCompiler`):** On JVM (Desktop/Server), compiles in-process via JDK 21's `ToolProvider.getSystemJavaCompiler()`, packages a standard `.jar` via `JarOutputStream`, and computes SHA-256. On Android/Native, returns a structured delegation message pointing to a paired JVM Cluster Lead Node.
5. **Gate 5 — Isolated Smoke Test & Perimeter Clamping:** Instantiates and smoke-tests the compiled JAR inside a disposable `URLClassLoader` with a strict execution timeout; clamps the manifest against `configs/global-perimeter.json` via `PerimeterEnforcementMerger`.
6. **Gate 6 — HITL Approval & Zero-Downtime Hot-Load:** In `USER_APPROVAL` mode, stages the verified plugin in `PENDING_APPROVAL` for inspection and 1-click `[Approve & Hot-Load]` / `[Reject]` in Aegin (`PluginForgeSettingsCard`). On approval (or `AUTONOMOUS`), `Reveila.hotLoadLocalPlugin(...)` swaps the `SystemProxy`, refreshes `ClusterService`, and logs every lifecycle step to `FlightRecorder`.

### 2.3 Key Components
- **`:reveila:core`:** `Constants.AI_SELF_IMPROVE_*`, `SystemContext.localPluginHotLoader` / `localPluginUninstaller`, `Reveila.hotLoadLocalPlugin(...)`.
- **`:reveila:ext`:** `PluginForgeModels`, `PluginCodeAuditor`, `PlatformPluginCompiler` (`commonMain` / `jvmMain` / `androidMain` / `nativeMain`), `PluginForgeService` (registered in `configs/shared/standard.json`), and `PluginForgeTool` (`plugin_forge`, registered in `ReveilaToolCoordinator` & `AgenticFabric`).
- **Servers (`:server:core`, `:server:ktor`, `:spring:core`):** `/api/forge/status`, `/settings`, `/pending`, `/plugins`, `/plugins/{id}`, `/approve/{id}`, `/reject/{id}`, `DELETE /plugins/{id}`.
- **`:apps:Aegin`:** `AeginBridge` forge APIs and `PluginForgeSettingsCard` mounted in `SettingsScreen`.

---

## 3. Platform Support Matrix (Server, Desktop, Mobile)

| Edition / Target | Standalone Forging & Hot-Load | Runtime Behavior |
| :--- | :--- | :--- |
| **Server Edition** (`:server:ktor` / `:spring:core`, JVM JDK 21) | **Supported (100% Native)** | Compiles in-process via `ToolProvider.getSystemJavaCompiler()`, packages `.jar`, runs isolated smoke tests, hot-loads via `Reveila.hotLoadLocalPlugin(...)`, and optionally broadcasts to Cluster Workers (`ai.self.improve.cluster.publish=true`). |
| **Desktop Edition** (`Aegin Desktop`, JVM) | **Supported (100% Native\*)** | Runs the identical JVM `PlatformPluginCompiler` and `PluginForgeService` locally without requiring a server. *\*Packaged desktop distributions must include the `jdk.compiler` module (`javac`) in the bundled runtime image.* |
| **Mobile Paired** (`Aegin Android` / `iOS` paired to a Cluster Lead) | **Delegated to Lead Node** | Mobile does not compile Java locally; forging and execution are delegated over Cluster RPC to the paired Desktop or Server Lead Node. |
| **Mobile Standalone** (`Aegin Android` / `iOS` with `system.standalone=true` or no Lead URL) | **Explicitly Blocked** | Neither Android ART nor iOS ships `javac` (and iOS App Store policy prohibits dynamic executable bytecode loading). Blocked at **Gate 0** in `PluginForgeService.isStandaloneMobileBlocked()`, omitted from `AgenticFabric` prompts, and disabled in Aegin Settings (`PluginForgeSettingsCard`) with instructions to pair with a Desktop or Server Lead Node. |

---

## 4. AI Context & Prompting Guidance ("How-To" Template Strategy)

To ensure LLMs reliably produce clean, compliant Java plugins **without wasting context tokens on every normal chat turn**:
- **Conditional, Just-in-Time Injection (Zero Token Waste When Disabled or Idle):**
  - When `ai.self.improve.enabled=false`, omit plugin-forging instructions entirely from the system prompt.
  - When `ai.self.improve.enabled=true`, include only a **1-line trigger hint** in the base system prompt (e.g., *"You have the `plugin_forge` tool to build and hot-load new Reveila plugins when requested or when no existing tool can solve a task."*).
  - Load the full **Plugin Authoring How-To Template** (`configs/templates/prompts/plugin-forge-howto.md`) **only on demand** (via `PromptTemplateRegistry` or Tool RAG when the user asks to create/extend a capability or when `plugin_forge` returns a schema/compile error).
- **Template Contents:** Minimal Java skeleton (`package com.reveila.forged;`), allowed JDK stdlib APIs, explicit list of `PluginCodeAuditor`-prohibited APIs, manifest `methods` schema, and smoke-test contract.
