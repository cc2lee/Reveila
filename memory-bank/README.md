# 🧠 Reveila-Suite Memory Bank

Architectural brain, specifications, and operational guides for **Reveila-Suite** and **Aegin (Compose Multiplatform)**.

> **Note on Confidential Architectural Artifacts:**
> Additional confidential architectural artifacts are stored outside the main workspace at `c:\IDE\Projects\Misc\Reveila`.

---

## 1. Architecture (`Architecture/`)
- [Platform Architecture & Project Structure](./Architecture/Platform%20Architecture%20%26%20Project%20Structure.md) — Monorepo map, KMP targets, adaptive UI breakpoints, and Cluster Lead Patch Server.
- [Tools & Agentic Capabilities](./Architecture/Tools%20%26%20Agentic%20Capabilities.md) — `AgenticFabric`, `virtual_browser` (`AndroidLiveBrowserDriver` + `HeadlessChromiumDriver` CDP), `workflow_plan`, `user_profile`, `password_manager`, and HITL approvals.
- [Unified Cluster Deployment Architecture](./Architecture/Unified%20Cluster%20Deployment%20Architecture.md) — Companion, Home Lab, Cloud VM, and Enterprise cluster topologies.
- [Database & Configuration Guide](./Architecture/Database%20%26%20Configuration%20Guide.md) — Property resolution precedence, `system.home` layout, and Docker PostgreSQL initialization.

## 2. Development & Operations (`Development/`)
- [Build and Run Guide](./Development/Build%20and%20Run%20Guide.md) — Gradle commands for Aegin Desktop, Android Emulator/APK/Play Store, WasmJS + Spring `bootJar`, and test suites.
- [UI Theme & Adaptive Layout Guide](./Development/UI%20Theme%20%26%20Adaptive%20Layout%20Guide.md) — JSON-driven multi-brand theming (`app_theme.json`) and responsive Compose layout.
- [Plugin Development](./Development/Plugin%20Development.md) — Authoring and packaging Reveila plugins.
- [App Store Initial Publishing Guide](./Development/App%20Store%20Initial%20Publishing%20Guide.md) — One-time manual release walkthrough for Google Play & Microsoft Store.

## 3. Architectural Decision Records (`ADR/` & `decisionLog.md`)
- [Decision Log](./decisionLog.md) — Chronological summary of key recent architectural decisions.
- [ADR 0001–0031](./ADR/) — Full historical ADR archive, including:
  - [ADR 0021 — Multi-Platform App Architecture and Dev Guide](./ADR/0021%20Multi-Platform%20App%20Architecture%20and%20Dev%20Guide.md)
  - [ADR 0022 — Reveila Core Kotlin Multiplatform](./ADR/0022%20Reveila%20Core%20Kotlin%20Multiplatform.md)
  - [ADR 0023 — Agentic AI Runtime Fabric and Sovereign Governance](./ADR/0023%20Agentic%20AI%20Runtime%20Fabric%20and%20Sovereign%20Governance.md)
  - [ADR 0024 — Databases](./ADR/0024%20Databases.md)
  - [ADR 0025 — Credential Management and Injection Architecture](./ADR/0025%20Credential%20Management%20and%20Injection%20Architecture.md)
  - [ADR 0026 — Reveila Runtime Cluster Architecture](./ADR/0026%20Reveila%20Runtime%20Cluster%20Architecture.md)
  - [ADR 0027 — Adaptive Multi-Platform UI, Live Browser & Cluster Patch Server](./ADR/0027%20Adaptive%20Multi-Platform%20UI%2C%20Live%20Browser%20%26%20Cluster%20Patch%20Server.md)
  - [ADR 0028 — Community Plugin Pool and Sovereign Distribution](./ADR/0028%20Community%20Plugin%20Pool%20and%20Sovereign%20Distribution.md)
  - [ADR 0029 — Decoupled Ktor Default Server and Optional Spring Boot Enterprise Shell](./ADR/0029%20Decoupled%20Ktor%20Default%20Server%20and%20Optional%20Spring%20Boot%20Enterprise%20Shell.md)
  - [ADR 0030 — Self-Improving Plugin Forge](./ADR/0030%20Self-Improving%20Plugin%20Forge.md)
  - [ADR 0031 — Self-Healing Runtime](./ADR/0031%20Self-Healing%20Runtime.md)

## 4. Archived Specifications & Diagrams
- `Archive/`: Superseded early specs (`Agency Perimeter.md`, `Agentic AI Showroom.md`, `Flight Recorder.md`) — **skip / do not read unless explicitly requested.**
- `Diagrams/`: [Double-Key Oversight Handshake](./Diagrams/Double-Key%20Oversight%20Handshake.svg) · [Physical Isolation + Multi-Model Consensus](./Diagrams/Physical%20Isolation%20%2B%20Multi-Model%20Consensus.svg) · [Elastic Agent Orchestration](./Diagrams/Elastic%20Agent%20Orchestration.mmd) · [Ref-in-the-Middle](./Diagrams/Ref-in-the-Middle.mmd) · [Reactive Pulse Architecture](./Diagrams/Reactive%20Pulse%20Architecture.md) · [Physical Isolation Diagram](./Diagrams/Physical%20Isolation%20Diagram.md)

## 5. Published Guides & Go-To-Market (`Publish/` & `GTM/`)
- `Publish/`: [Platform Overview & Architecture](./Publish/Reveila%20Platform%20Overview%20%26%20Architecture.md) · [Developer Guide & Tutorials](./Publish/Reveila%20Developer%20Guide%20%26%20Tutorials.md) · [User Guide](./Publish/User%20Guide.md)
- `GTM/`: [Licensing](./GTM/Licensing.md) · [Marketing](./GTM/Marketing.md) · [Monetization](./GTM/Monetization.md)
