# Reveila-Suite: The Business OS Fabric Built to Scale AI Operations

> **Scale AI Operations — Not Just Models. Cloud or On-Premises.**
> Built on **Kotlin Multiplatform (`reveila:core`, `reveila:ext`)**, **Guarded Sandbox Runtimes (`reveila:rt`)**, and **Non-Disruptive Server & Edge Adapters (`spring:core`, `apps:Aegin`)**, Reveila is an **infinitely extensible, cloud-ready dynamic Business OS** combining an **Integrated Multi-Model AI Intelligence Hub**, **Smart Performance-Cost Auto-Routing**, and an **Open Community Software Marketplace**—built to scale AI-powered applications from a single device to global enterprise fleets.

**Companion Guides:** Ready to build? See [Reveila Developer Guide & Tutorials](./Reveila%20Developer%20Guide%20%26%20Tutorials.md) and [ADR-0028: Community Plugin Pool & Sovereign Distribution](../ADR/0028%20Community%20Plugin%20Pool%20and%20Sovereign%20Distribution.md).

---

## 1. Executive Introduction: Beyond an Agentic Orchestrator — A Dynamic Business OS

Most AI frameworks stop at chaining prompts or orchestrating Python scripts. Real businesses and developers need far more than an agent loop—and face an uncomfortable trade-off:

* **Build from scratch or stitch raw AI libraries together**, and you spend months rebuilding foundational OS plumbing: component lifecycle, dependency injection, encrypted secret storage, RBAC, audit trails, REST gateways, multi-node clustering, offline survivability, and container sandboxing.
* **Adopt single-vendor cloud AI SDKs**, and you inherit privacy liabilities, runaway token bills from using one oversized model for every task, vendor lock-in, and zero on-premises control.
* **Bolt AI agents onto legacy systems**, and teams either risk dangerous prompt-to-action execution or are forced into disruptive, multi-quarter rewrites.

**Reveila-Suite is beyond a simple Agentic AI Orchestrator—it is an infinitely extensible, cloud-ready dynamic Business OS** built for the defining challenge of the next decade: **scaling AI operations in real businesses** (not just scaling LLMs). It runs identically in the **cloud, on-premises, air-gapped VPCs, desktops, or mobile edge devices** and scales AI-powered applications across four reinforcing dimensions:

1. **Infrastructure & Fleet Scale (Dynamic Business OS Fabric):** Runs identically from a single edge device to self-healing Lead/Worker clusters (`ClusterService`), with compute-tier profiles (`LOW`/`MEDIUM`/`HIGH`/`SUPER`), multi-tenant RBAC, scheduled autonomous workers, non-disruptive legacy wrapping, and zero-restart Lead-driven fleet upgrades.
2. **Capability & Ecosystem Scale (Open Community Software Marketplace):** Hot-deployable isolated plugins (`PluginProvisioner` + Community Plugin Pool) combined with two-stage **Tool RAG (`DynamicToolProvider`)** allow organizations and solo developers to expand AI-powered business software indefinitely—without bloating LLM context or redeploying core systems.
3. **Economic Scale (Integrated Multi-Model AI Intelligence Hub + Smart Performance-Cost Auto-Routing):** `TaskCapabilityRouter` + `AutoModelRouter` automatically select the optimal model for every single task by balancing capability floor, per-model token pricing, live latency, health, and privacy—keeping routine tasks at \$0 on-device and reserving expensive frontier models strictly for deep reasoning so 10× operational volume never means 10× API spend.
4. **Governance & Trust Scale:** Security scales *automatically* with autonomy via multi-tenant isolation, forced `global-perimeter.json` intersection, blind `SecretManager` injection, Dual-Model Governance Audits, HITL approvals, Kill Switch, and Flight Recorder forensic trails.

| Traditional AI / App Stack | With Reveila-Suite (Dynamic Business OS) |
| :--- | :--- |
| Thin prompt-chaining or agent library; you still build the entire business app, auth, cluster, and ops stack. | **Cloud-ready Business OS** (`reveila:core` + `reveila:ext`) with pre-baked lifecycle, cluster fabric, RBAC, secrets, REST gateway, and hot-deploy plugins—cloud or on-prem. |
| Separate server backend, mobile logic, and desktop agent codebases. | **Write core logic once in Kotlin Multiplatform (`commonMain`)** targeting JVM/Spring Boot, Android, Apple (iOS/macOS), Windows (`mingwX64`), and Linux (`linuxX64`). |
| Unbounded `@tool` functions executing arbitrary code directly inside host memory. | **Security Perimeters, JIT tokens, Blinded Secrets, Dual-Model Audits, Human-In-The-Loop (HITL) approvals, and gVisor Docker sandboxes.** |
| Single-model vendor lock-in or manual model switching with unpredictable API bills. | **Integrated Multi-Model Intelligence Hub + Smart Performance-Cost Auto-Routing**: \$0 on-device `LocalLlamaProvider` for local transforms, automatic cost-optimal cloud routing (`OpenAI`, `Gemini`, OpenAI-compatible) for live retrieval & deep reasoning. |
| Closed, hard-coded integrations that require full redeploys. | **Open Community Plugin Pool & Software Marketplace** (`PluginProvisioner`, SHA-256 verification, `global-perimeter.json` enforcement, plus zero-restart Cluster Lead upgrades). |
| Legacy monoliths left untouched or rewritten from scratch. | **Non-disruptive wrapping**: expose existing Java/Spring/service components over a unified Proxy Bus and `/api/components/{componentName}/invoke` without rewriting callers. |

---

## 2. Core Architectures

Reveila is organized around four reinforcing architectural pillars built for **speed-to-market** without compromising **extensibility** or **zero-trust control**.

```mermaid
flowchart TB
    subgraph Clients["Client & Edge Surfaces"]
        Aegin["apps/Aegin (Android / Sovereign Edge UI)"]
        Web["Aegin WasmJS Web UI & External API Clients"]
        JavaCLI["apps/java-test & Embedded JVM Apps"]
    end

    subgraph Adapters["Driving & Platform Adapters (Hexagonal Ports)"]
        Spring["spring/core (ApiController, SecurityConfig, OversightInterceptor)"]
        Platform["PlatformAdapter (SpringPlatformAdapter / BasePlatformAdapter / Android / Native)"]
    end

    subgraph Core["reveila:core (Pure KMP Engine)"]
        Engine["Reveila Engine & SystemContext (DAG Startup, ChildFirstClassLoader / Hot-Deploy)"]
        Bus["Universal Proxy Bus & ManagedInvocation"]
        Sec["SecurityPerimeter ∩ Global Perimeter · SecretManager (JIT) · JsonSchemaEnforcer · FlightRecorder"]
        Registry["MetadataRegistry (configs/plugins/*.json + exportToMCP)"]
    end

    subgraph AI["reveila:ext (Agentic AI & Governed Tools)"]
        Router["TaskCapabilityRouter & PromptTemplateRegistry"]
        Fabric["AgenticFabric & AutonomousAgent (TaskExecutionSandbox, KillSwitch)"]
        Tools["ReveilaToolCoordinator + DynamicToolProvider (Tool RAG) + KnowledgeVault"]
        Providers["LlmProviderFactory (LocalLlamaProvider · OpenAiLlmProvider · GeminiLlmProvider)"]
    end

    subgraph Runtime["reveila:rt (Isolated Sandbox Execution)"]
        Docker["DockerGuardedRuntime (gVisor / runsc containers + JIT Callbacks)"]
    end

    Clients --> Adapters
    Aegin --> Core
    JavaCLI --> Core
    Adapters --> Engine
    Core --> AI
    Bus --> Runtime
```

### 2.1 Pre-Baked Foundation (Zero Plumbing Overhead)

Rather than rebuilding enterprise infrastructure on every project, Reveila ships a ready-to-run component fabric:

* **Declarative Component Topology:** Services and domain components are declared in `configs/shared/standard.json` and platform overlays (`configs/java/java.json`, `configs/spring/spring.json`, `configs/android/android.json`). The `Reveila` engine resolves dependencies, validates manifests with `ConfigurationLinter`, and manages ordered `start()` / `shutdown()` lifecycles via `SystemProxy`.
* **Built-In Operational Services:** `DataService` (pluggable repository persistence), `UsageTracker` (LLM token & cost logging), `FlightRecorder` (forensic reasoning and action trails), `InboundWebhookService`, and `AgentSessionManager` (persistent multi-space session history) work out of the box.
* **Standalone or Clustered Universal OS Mode:** Controlled through `reveila.properties` (`system.standalone=true/false`), the identical application core runs embedded on a single edge device or across a peer-routed Spring Boot cluster.

### 2.2 Flexibility via Hexagonal Multiplatform & Hot-Deploy Plugins

* **Single Codebase Across Server & Edge:** Core business, AI orchestration, RAG (`KnowledgeVault`), and governed tools live in `commonMain` Kotlin Multiplatform, compiling cleanly to **JVM 17**, **Android**, **iOS/macOS (`XCFramework`)**, **Windows (`mingwX64`)**, and **Linux (`linuxX64`)** (see [reveila/core/build.gradle.kts](../../reveila/core/build.gradle.kts)).
* **Clean Hexagonal Ports (`PlatformAdapter`):** Filesystem, concurrency locks, scheduling, HTTP engines, and native cryptography sit behind uniform ports (`PlatformFileSystem`, `PlatformHttpEngine`, `Cryptographer`, `PlatformLock`).
* **Plugin ≠ AI Tool Governance:** Deployable runtime plugins (`configs/plugins/*.json`) and AI-callable tools are intentionally separated. Standard service plugins (such as [EchoService.json](../../system-home/standard/configs/plugins/EchoService.json)) run privately without bloating LLM context; setting `"expose_as_tool": true` or `"tool_definitions"` in JSON turns any plugin into a discoverable, governed AI tool via [MetadataRegistry.kt](../../reveila/core/src/commonMain/kotlin/com/reveila/safety/MetadataRegistry.kt) without changing core engine code.
* **Isolated Hot-Deploy Plugins:** JVM plugins load inside `ChildFirstURLClassLoader`, isolating plugin dependencies from the host application.

### 2.3 Security & Control (Defense in Depth)

Reveila treats LLM output and third-party plugins as **untrusted intent until validated**:

1. **Prompt & Response Guardrails (`GovernancePolicy` & `AiIntentValidator`):** Governed by [governance-policy.json](../../system-home/standard/configs/governance-policy.json), prompts are scored for injection patterns and prohibited shell/SQL commands, while responses pass through DLP redaction (SSN, private keys, cloud API keys, JWTs).
2. **Dual-Model Governance Audit & Configurable Enforcement (`ai.governance.action`):** When `dualModelGovernance` is active and a prompt matches `restrictedKeywords` or elevated risk, `AgenticFabric` (across both the agentic loop and local streaming paths) invokes the secondary Governance LLM with the flagged policy keywords. Enforcement defaults to **`Block Prompt`** (and is strictly locked to `Block Prompt` in `enterprise` edition); in `individual` edition, users may optionally select **`Confirm Continue`** so restricted-keyword flags prompt a confirmation dialog (or 4-digit OTP over Email) while prompt injections and prohibited system commands remain hard-blocked.
3. **Least-Privilege Perimeter Intersection:** Global bounds (`global-perimeter.json`) are intersected (`SecurityPerimeter.intersect(...)`) with plugin-specific `agency_perimeter` limits so the **most restrictive** memory, CPU, timeout, network access, domain whitelist, and delegation policy always wins.
4. **Zero-Knowledge Credentials (`SecretManager` & `PasswordManager`):** Secrets and logins stay outside LLM prompts. Tools support blinded `SEC:<key>` environment injection (`TerminalTool`) and domain-scoped `autofillLogin` (`VirtualBrowserTool`), alongside short-lived **JIT tokens** for sandbox callbacks.
5. **Human-In-The-Loop (HITL) & Interactive Takeover (`ToolActivityHub`):** Non-read-only tool actions and missing credentials pause cleanly with `AI_STATUS_ESCALATE` (`APPROVAL_REQUIRED`), allowing the user to review/edit commands or grant scoped permissions (`Approve Once` / `Always Allow`). During browser automation, CAPTCHAs or 2FA trigger seamless user takeover (`request_takeover`) and return-control handoff.
6. **Container Isolation (`reveila:rt`):** [DockerGuardedRuntime.java](../../reveila/rt/src/main/java/com/reveila/rt/DockerGuardedRuntime.java) executes isolated plugins inside gVisor (`runsc`) containers bounded by `SecurityPerimeter` and wired back through signed, version-checked JIT callbacks.

### 2.4 Speed-to-Market

* **Pure-Config Agent Workflows & Tool Controls:** Add scheduled autonomous jobs by dropping JSON into `tasks/*.json` (like [daily-news.json](../../system-home/standard/tasks/daily-news.json)), tune hybrid routing in [capabilities.json](../../system-home/standard/configs/capabilities.json), and toggle plugin tool availability, model size floors (`min_parameter_size_b`), or routing keywords purely in `configs/plugins/*.json`.
* **Built-In Model Tuning (`PromptTemplateRegistry`):** Adapts automatically across local GGUF models (`Qwen 2.5`, `Gemma 2`, `Llama 3`, `Phi-3`, `Mistral`) and Cloud APIs (`OpenAI`, `Gemini`, local OpenAI-compatible servers) using markdown frontmatter templates under `configs/templates/prompts/`. Small local models (`<= 2.2B`) automatically stay on lightweight `CONVERSATIONAL` prompting unless a turn clearly requires tools.

### 2.5 Open Community Ecosystem & Software-Focused Marketplace

Reveila is architected as an **open, community-driven software ecosystem** (similar to the Android app ecosystem) powered by `PluginProvisioner`, `ClusterService`, and `MetadataRegistry`:

* **Public Open Marketplace (Individual / Community Mode):** Solo developers and software vendors publish JVM/MCP plugins (`.jar` + JSON manifest + SHA-256 digest) to a shared plugin pool (`plugin.pool.url` / `catalog.json`). Instance owners browse the catalog and explicitly choose which software plugins to install and hot-start on their Desktop or Server—with mandatory SHA-256 verification and automatic `configs/global-perimeter.json` enforcement so third-party software can never escalate privileges.
* **Enterprise Automated Fleet Distribution (Cluster Lead Mode):** In enterprise deployments (cloud or on-premises), the Cluster Lead curates approved plugins, mirrors artifacts over LAN/VPC (`/api/cluster/plugins/*`), and assigns plugins by target (`ALL`, `ROLE:*`, `POWER:*`, `NODE:*`). Running Worker nodes receive `reveila_plugin_updates` pulses and automatically hot-upgrade to newer verified versions with zero downtime.

---

## 3. Agentic AI, Legacy Integration & Competitive Comparison

### 3.1 The Integrated AI Intelligence Hub (Multi-Model & Performance-Cost Auto-Routing)

Rather than treating AI as an external add-on, Reveila embeds an **Integrated Multi-Model AI Intelligence Hub** (`reveila:ext`) directly inside the Business OS:

* **Smart Performance-Cost Auto-Routing & Extensible Capability Map (`TaskCapabilityRouter` + `AutoModelRouter` + `LlmProviderFactory`):** Automatically chooses the best performance-cost AI model for every task. It classifies prompts across 6 built-in categories (`LOCAL_TEXT_TRANSFORM`, `LOCAL_STRUCTURED_EXTRACT`, `LOCAL_DEVICE_ACTION`, `CLOUD_LIVE_RETRIEVAL`, `CLOUD_DEEP_REASONING`, `CLOUD_MULTI_STEP_AGENT`) plus **user-defined custom capabilities** (e.g., `"Video Generation"`) indexed in an in-memory `capabilityToProviders` map. Eligible configured providers are ranked **local-first** (**On-Device → Self-Hosted → Cloud**) by capability floor, per-model pricing (`Model.Pricing` / `Cost.Per1MTokens` in `llm.json`), live EWMA latency, and health telemetry—keeping private/routine work at \$0 on-device, automatically falling back to a capable Cloud/Self-Hosted model when no on-device GGUF model is installed, and reserving frontier models strictly for deep reasoning or multi-step workflows.
* **Hardware-Validated Local GGUF Selection (`ModelTierCatalog` + `DesktopHardwareProbe`):** Automatically inspects RAM, free disk space, CPU cores, and GPU/VRAM (Apple Silicon unified memory, NVIDIA `nvidia-smi`, Windows 64-bit GPU VRAM, Linux `rocm-smi`) to recommend the right local GGUF model and step down automatically when VRAM or disk space is constrained.
* **Bounded Agentic Execution Loop ([AgenticFabric.kt](../../reveila/ext/src/commonMain/kotlin/com/reveila/ai/AgenticFabric.kt)):** Orchestrates iterative reasoning (`COMPLETED`, `TOOL CALL`, `ESCALATE`, `INSUFFICIENT CONTEXT`, `FAILED`) within `aiLoopLimit`, supports both prompt-structured JSON `"tool-call"` envelopes and native OpenAI/Gemini `tool_calls`, suppresses repetition loops (`AiResponseValidator`), and persists session checkpoints across HITL approvals.
* **Minimal General Tools + Sandboxed Vault Persistence (`ReveilaToolCoordinator` & `VaultDocumentTool`):**
  * Ships a compact general-purpose core toolset — **Web Browser** (`virtual_browser` with live interactive link clicking and manual takeover), **Sandboxed Document Save** (`vault_save_document` + `VaultPathGuard` strictly confining AI-generated files to `<VaultRoot>/AI-Generated/` and pinned folders), **Enterprise Notifications** (`enterprise_notify`), **Command Terminal** (`terminal` with blinded secrets and root sandbox guard), **File Downloader** (`resumable_download`), plus **Secret Vault / Password Manager**.
  * Scales cleanly to specialized tool ecosystems via vector search + reranking **Tool RAG** (`DynamicToolProvider`) combined with per-model manifest filtering (`cloudOnly`, `minParameterSizeB`, `allowedModels`).
* **Multi-Worker Background Tasks, Unified Remote Control & Text Commands (`AutonomousAgent` + `ChatConnectorRegistry` + `TextChannelCommandParser` + `EnterpriseChannelHub`):** Scans `<system.home>/tasks` periodically in isolated `TaskExecutionSandbox` workers (unified into a single `Tasks` space), dispatches proactive alerts to **Slack**, **Microsoft Teams** (Adaptive Cards), **Email**, and (in `individual` edition) **Custom Webhooks** using `SecretManager`-encrypted `REF:` credentials, and provides a unified **`PendingRemoteDecision`** OTP flow (`APPROVE <code>` / `DENY <code>`) across Email tool escalations, Individual `Confirm Continue` notices, and paused background tasks. Text-only channels (Email, Slack, Teams, WhatsApp) also support **`@file`/`@folder`** Knowledge Vault scoping and instant **`/command`** controls (`/status`, `/tasks`, `/files`, `/model`, `/stop`, `/kill`, `/approve`, `/deny`, `/help`), while live chat and background Kill Switches both abort in-process native `llama.cpp` inference immediately (`nativeAbortGeneration`).
* **Edition-Gated Governance & White-Label Manufacturing (`app.edition`, `node.runtime`, `app_theme.json`):**
  * Separates **policy edition** (`app.edition=individual|enterprise`, unlocking personal governance-policy editing and custom webhooks for consumers while IT-locking them for enterprises) from **runtime footprint** (`node.runtime=mobile|desktop|server` — unified cluster protocol across Phone, Desktop embedded HTTP, and Spring Boot / Docker Internet servers).
  * Drives corporate colors, light/dark modes, typography, and pill button states from a single swap-in `app_theme.json` for rapid enterprise white-labeling.
* **Scoped Private Knowledge & Change Ledger (`KnowledgeVault`):** Indexes nested workspace folders locally, constrains RAG retrieval to user-selected directories, and tracks file additions/modifications via OS `lastModified` timestamps and a persisted `vault-change-log.json` ledger (`recent_changes` tool action).

### 3.2 Legacy Integrations Without Disruption

Organizations rarely have the luxury of rewriting core systems to adopt AI. Reveila lets existing Java backends, Spring Boot applications, databases, and internal microservices participate safely without altering existing callers:

1. **Expose Existing Services via the Proxy Bus:** Declare a legacy class or thin adapter in `configs/shared/*.json` or `configs/plugins/*.json`. Existing callers remain untouched; new workflows and agents invoke the service uniformly via `SystemContext.getProxy(name)` or `ManagedInvocation`.
2. **One Unified Endpoint for Every Component ([ApiController.java](../../spring/core/src/main/java/com/reveila/spring/system/ApiController.java)):** `POST /api/components/{componentName}/invoke` accepts a versioned [MethodDTO](../../spring/core/src/main/java/com/reveila/spring/system/MethodDTO.java), enforcing API compatibility, RBAC (`Subject` / `RolePrincipal`), and `OversightInterceptor` governance without writing custom REST controllers per integration.
3. **Zero-Rewrite Opt-In & Safe Argument Binding:** Legacy plugins stay non-AI by default until `"expose_as_tool": true` is configured, and [ManagedInvocation.kt](../../reveila/core/src/commonMain/kotlin/com/reveila/safety/ManagedInvocation.kt) binds named JSON arguments from LLMs into declared JVM parameter order automatically.
4. **Hard Isolation for Untrusted Binaries:** High-risk legacy wrappers can run inside `DockerGuardedRuntime` (`gVisor`) and communicate back with the host exclusively through expiring JIT callback tokens (`ManagedInvocation.handleCallback`).

### 3.3 Direct Comparison: Reveila vs. LangChain vs. AutoGen

| Dimension | **Reveila-Suite** | **LangChain / LangGraph** | **Microsoft AutoGen** |
| :--- | :--- | :--- | :--- |
| **Architectural Scope** | Full **KMP Application Runtime + Sovereign Agentic Fabric + Security Control Plane**. | Python / TypeScript **LLM chaining and graph orchestration library**. | Python / .NET **multi-agent conversation framework**. |
| **Platform Reach** | **Server (Spring Boot / JVM), Android, iOS, macOS, Windows, Linux** from one `commonMain` core. | Server-centric Python / Node (mobile apps require separate backends and client stacks). | Server-centric Python / .NET (no unified mobile/native edge runtime). |
| **Security, Secrets & Governance** | Built-in `SecurityPerimeter` intersection, RBAC `Subject`, `SecretManager` JIT tokens, blinded `SEC:` env injection, DLP redaction, Dual-Model Governance Audit, HITL approval gates. | Middleware/callbacks are developer-assembled; tools typically execute in host process context unless wrapped separately. | Supports Docker code executors for agents, while RBAC, credential blinding, DLP, and perimeter intersection are left to the app team. |
| **Container Sandboxing** | Native **`DockerGuardedRuntime` (gVisor `runsc`)** driven directly from `SecurityPerimeter` manifests + JIT host callbacks. | External/DIY integrations. | Built-in Docker code-execution containers without unified host-bus JIT callback tokens. |
| **Plugin vs. Tool Governance** | **Config-driven Plugin ≠ Tool**: deploy plugins independently, opt in per tool via JSON (`expose_as_tool`, `cloud_only`, `min_parameter_size_b`), plus two-stage **Tool RAG**. | Code-first `@tool` bindings; selective tool filtering is assembled manually per graph. | Functions registered per conversable agent in Python code; no manifest-level model/size gating. |
| **Offline & Edge Sovereignty** | Native `LocalLlamaProvider` (GGUF), `TaskCapabilityRouter` (offline vs. cloud), local `KnowledgeVault`, and small-model prompt safety (`<= 2.2B` guardrails). | Requires external Ollama/llama.cpp wiring plus custom routing logic. | Assumes external inference APIs; no built-in small-edge prompt degradation guards. |
| **Legacy Enterprise Integration** | Unified Proxy Bus + `POST /api/components/{name}/invoke` + `ChildFirstURLClassLoader` plugin isolation + Spring Boot Admin support. | Requires custom FastAPI/HTTP wrapper services around legacy systems. | Requires custom Python wrappers around existing enterprise systems. |
| **Human-In-The-Loop** | Built-in authorization modals (`APPROVAL_REQUIRED`), editable terminal script review, & live browser takeover (`CAPTCHA` / `2FA` handoff). | `interrupt()` checkpoints in LangGraph (UI & takeover mechanics built separately). | Console/chat `HUMAN_INPUT_MODE` hooks (live WebView takeover & vault built separately). |

**Summary Verdict:**
Choose **LangChain/LangGraph** or **AutoGen** when prototyping Python-based LLM workflows inside a notebook or standalone AI microservice. Choose **Reveila-Suite** when delivering **complete multi-platform software or governed enterprise AI applications** that demand pre-baked infrastructure, non-disruptive legacy integration, offline edge sovereignty, and enforceable security boundaries from Day 1.


### 1. How the "Conductor + Specialists" Pattern Works

Instead of expecting one LLM to do everything, Reveila splits the work into two roles:

* **Main Worker LLM (The Conductor):** Owns the conversation history, Spaces, and standing instructions. It plans the steps, delegates media sub-tasks to the right specialist, and synthesizes the final response for the user.
* **Specialist Models (Per-Capability Workers):** Configured per modality (`VISION`, `IMAGE_GEN`, `AUDIO_IN`, `AUDIO_OUT`, `VIDEO_IN`), each chosen for what it does best (cloud or local on-device).

```mermaid
flowchart LR
    User["User Prompt + Attachments<br/>(Photo / Audio / Video / PDF)"]
    Conductor["Main Worker LLM<br/>(Planner & Finalizer)"]
    Vision["Vision Specialist<br/>(e.g. Gemini / Local VLM)"]
    Audio["Audio Specialist<br/>(e.g. Local Whisper / Cloud)"]
    Video["Video Specialist<br/>(e.g. Gemini Video)"]
    ImgGen["Image-Gen Specialist<br/>(e.g. Imagen / GPT-Image / Flux)"]

    User --> Conductor
    Conductor -->|Understand photo| Vision --> Conductor
    Conductor -->|Transcribe audio| Audio --> Conductor
    Conductor -->|Analyze video| Video --> Conductor
    Conductor -->|Generate visual| ImgGen --> Conductor
    Conductor --> Final["Final Unified Response<br/>(Text + Generated Media)"]
```

#### Concrete Single-Prompt Example
> *"Look at this photo of my living room, give me 3 redesign ideas as a numbered list, and generate a preview image of Option 1."*

1. **Vision Specialist** inspects the attached photo → returns structured details (layout, lighting, colors, furniture).
2. **Main Worker LLM** creates the 3 ideas (automatically following the user's standing *"numbered list"* instruction) and calls `generate_image` for Option 1.
3. **Image-Gen Specialist** generates the image and returns the saved file/attachment.
4. **Main Worker LLM** delivers one cohesive final response containing the numbered list + the preview image.

---

### 2. Two Clean Ways Reveila Handles Multimodal Tasks

1. **Smart Input Pre-Processing (Attachments on `ReveilaMessage`)**
   * Extend [ReveilaMessage.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/ai/ReveilaMessage.kt) and [LlmRequest.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/ai/LlmRequest.kt) with typed `MediaAttachment` items (`IMAGE`, `AUDIO`, `VIDEO`, `DOCUMENT` + `mimeType`, `filePath`/URI).
   * **Native pass-through:** If the active Worker LLM already declares `VISION` / `AUDIO_IN` / `VIDEO_IN`, Reveila sends the attachment directly in one round-trip (lowest latency).
   * **Automatic specialist bridge:** If the active Worker LLM is text-only (e.g., an on-device Qwen GGUF), Reveila automatically routes the attachment to the configured Vision/Audio/Video specialist first, injects its structured extraction into the prompt, and lets the main Worker LLM finish the answer.

2. **Specialist Capabilities as Built-In Tools**
   * Expose generative/transformative specialists as tools in `ReveilaToolCoordinator` (`generate_image`, `analyze_media`, `transcribe_audio`, `text_to_speech`).
   * The main Worker LLM decides *when* and *how many times* to call them during its existing multi-turn agentic loop in `AgenticFabric`, with every specialist call automatically tracked in `FlightRecorder` (same `traceId`) and `UsageTracker`.

---

### 3. How Users Configure Multiple Specialists

In **Settings → AI Models (Capability Routing)**, users assign a model per capability (or leave it on **Auto**):

| Capability | Cloud Specialist Example | Sovereign / Local Option |
| :--- | :--- | :--- |
| **Main Chat & Reasoning** | Auto / Gemini / OpenAI | Local GGUF (Qwen / Llama) |
| **Vision (Photos & Screenshots)** | Gemini / GPT-4o | Local VLM (Gemma 3 / Qwen-VL) |
| **Image Generation** | Imagen / GPT-Image | Local Flux / Stable Diffusion |
| **Audio Transcription (STT)** | Gemini / OpenAI Whisper | On-device `whisper.cpp` |
| **Video Analysis** | Gemini (native video) | Keyframe extraction + Vision model |
| **Governance / Safety Audit** | Independent secondary LLM | Local Guard SLM |

### Why This Is a Big Win for Reveila
* **No vendor lock-in:** Mix the strongest model for each modality in a single task.
* **Privacy by modality:** Keep sensitive voice memos or private photos on-device (local Whisper / local VLM) while still using a cloud specialist for non-sensitive image generation.
* **Cost control:** Only wake expensive multimodal/image-gen models on the exact steps that need them.

### Blind secret injection in Reveila tools

**It happens 100% locally inside the tool layer using "Blind Secret Injection."** The remote LLM only ever sees a symbolic handle (like `SEC:web:portal.acme.com` or `SEC:api:api.stripe.com`), never the actual password or API key.

---

### How Blind Injection Works End-to-End

```mermaid
sequenceDiagram
    participant User as User (Aegin UI)
    participant Vault as PasswordManager / SecretManager (Local Encrypted)
    participant LLM as Remote LLM (Cloud)
    participant Tool as Local Reveila Tool (Browser / Terminal / HTTP)
    participant Target as Website / External API

    User->>Vault: Enters URL + Password/API Key via 🔐 Card (never in chat)
    User->>LLM: "Sign into portal.acme.com using SEC:web:portal.acme.com"
    LLM->>Tool: tool-call: virtual_browser.login(domain="portal.acme.com")
    Tool->>Vault: Local in-process lookup (decrypts in RAM)
    Tool->>Target: Fills & submits login form / sends Authorization header
    Target-->>Tool: Logged-in HTML / API JSON response
    Tool-->>LLM: Scrubbed page snapshot / response (zero secret values)
```

---

### 1. Website Sign-In (Already Built In)
* **What the LLM sends:**
  ```json
  { "name": "virtual_browser", "arguments": { "action": "login", "domain": "portal.acme.com", "submit": true } }
  ```
  *(Also supported via `password_manager` → `autofill` and `secret_manager` → `inject_login`.)*
* **What happens locally:** [VirtualBrowserTool.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/tools/browser/VirtualBrowserTool.kt#L79-L85) calls `browser.autofillLogin(domain, ...)` which fetches the encrypted credential from `PasswordManager` in-process, fills and submits the form directly, and returns **only** the post-login page snapshot (`getPageSnapshotForLlm()`).
* **Domain pinning:** Because credentials are stored against a specific URL/domain (`portal.acme.com`), a prompt-injected LLM cannot ask the browser to autofill `portal.acme.com`'s password onto `evil-phishing.com`.

### 2. API Key / Token Injection (Already Built In)
* **Terminal / Scripts (`TerminalTool`):** The LLM passes `secretEnv: { "API_KEY": "SEC:api:api.stripe.com" }`. `TerminalTool` resolves `SEC:...` locally via `SecretManager.resolveSecretReference(...)` and injects it **only** into the child process's environment variables—never into the command text or LLM prompt.
* **Outbound Channels (`EnterpriseChannelHub`):** Resolves `REF:<KEY>` / `SEC:<KEY>` blindly at HTTP send time into the `Authorization: Bearer <token>` header.
* **Future REST / API Tool:** Follow the exact same pattern—the LLM passes `headers: { "Authorization": "Bearer SEC:api:api.stripe.com" }`, the local HTTP tool resolves `SEC:...` in-memory right before sending the request, and never logs or returns the resolved header.

### 3. Three Guardrails That Prevent Accidental Leaks
1. **No secret-reading tool:** [SecretManagerTool.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/tools/secrets/SecretManagerTool.kt) and [PasswordManagerTool.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/tools/browser/PasswordManagerTool.kt) only expose `list` / `has` / `get` (metadata only)—there is **no** action that returns a plaintext password or API key to the LLM.
2. **Tool-output scrubbing:** Any tool that resolves a secret should scrub that exact secret string (`output.replace(resolvedSecret, "[REDACTED_SECRET]")`) from stdout/error bodies before passing the tool result back to the LLM (prevents an API error or `echo $API_KEY` from leaking it).
3. **Output DLP (`GovernancePolicy` + `AiResponseValidator`):** Even as a last line of defense, [GovernancePolicy.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/core/src/commonMain/kotlin/com/reveila/safety/GovernancePolicy.kt#L172-L195) scans and redacts cloud keys, private keys, JWTs, and sensitive patterns automatically.


Both halves work through **metadata-only discovery + pre-flight checks in `ReveilaToolCoordinator`**, so the LLM never guesses and never sees a secret value.

---

### 1. How the LLM Knows Which `SEC:` / `REF:` Key Name to Use

There are **3 ways already built into Reveila**:

1. **Metadata-Only Discovery (`list` actions):**
   * The LLM can call `secret_manager` (`{"action": "list"}`) or `password_manager` (`{"action": "list"}`).
   * Both return **metadata only**—key name, category, domain, and username, **never** the password or API key (e.g., `api:api.stripe.com`, `web:portal.acme.com`).
   * The LLM picks the matching handle and passes `SEC:api:api.stripe.com` into the target tool.
2. **Domain Auto-Matching (No Key Name Needed for Websites):**
   * For website sign-ins, the LLM doesn't even need a key name—it simply calls `virtual_browser` (`{"action": "login", "domain": "portal.acme.com"}`).
   * `PasswordManager.findCredentialForUrl(...)` matches the URL/domain locally and autofills in-process.
3. **Direct Safe Reference from the 🔐 Credential Card:**
   * When the user clicks **Save & Reference in Chat** in [CredentialVaultInputCard.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/components/CredentialVaultInputCard.kt), the UI inserts the exact non-secret handle (`SEC:web:portal.acme.com` or `SEC:api:api.stripe.com`) straight into the prompt.

*(Optional optimization: you can also inject a 1-line metadata-only list of saved vault handles like `Saved Vault Keys: web:portal.acme.com, api:api.stripe.com` into the system prompt so the LLM skips the `list` round-trip.)*

---

### 2. How the MCP Tool / Runtime Knows Sign-In or an API Key Is Required

Three signals trigger credential injection or user prompting:

1. **MCP Manifest Declaration (`PluginManifest`):**
   * Every registered tool/plugin declares `secret_parameters` (e.g., `password`, `api_key`, `token`, `secret`) and its JSON `inputSchema` in `MetadataRegistry` ([ReveilaToolCoordinator.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/ai/ReveilaToolCoordinator.kt#L341-L345)).
   * The tool schema tells the LLM which parameter expects a `SEC:<key>` handle (e.g., `secretEnv` on `terminal`, or `apiKeyRef` on an API plugin).
2. **Pre-Flight Vault Check (`inspectMissingCredentials`):**
   * Before executing a tool, [ReveilaToolCoordinator.kt](file:///c:/IDE/Projects/Reveila-Suite/reveila/ext/src/commonMain/kotlin/com/reveila/ai/ReveilaToolCoordinator.kt#L960-L995) checks `PasswordManager` (for browser/login actions) and `SecretManager` (for any `SEC:` references in `secretEnv`).
   * **Found:** Injects blindly and executes immediately.
   * **Missing:** Pauses the agent and emits `APPROVAL_REQUIRED` (`requiresCredentials = true`, `credentialType = WEBSITE_LOGIN | SECRET_KEY`, `credentialDomain` / `credentialKey`). Aegin pops up `WaitingForUserBanner` so the user enters the credential securely once, saves it to the vault, and resumes the agent automatically.
3. **Runtime Page / HTTP Signal:**
   * **Websites:** `VirtualBrowser` returns a structured page snapshot showing a password input / login form → the LLM sees sign-in is required and calls `virtual_browser.login(domain)`.
   * **APIs:** An HTTP `401 Unauthorized` / `403 Forbidden` response tells the LLM an API key is missing/invalid → the LLM checks `secret_manager.list` or asks the user to add one via the **🔐** Credential Vault card.