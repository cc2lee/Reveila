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

## 3. Architectural Decision Records (`ADR/` & `decisionLog.md`)
- [Decision Log](./decisionLog.md) — Chronological summary of key recent architectural decisions.
- [ADR 0001–0027](./ADR/) — Full historical ADR archive, including:
  - [ADR 0021 — Multi-Platform App Architecture and Dev Guide](./ADR/0021%20Multi-Platform%20App%20Architecture%20and%20Dev%20Guide.md)
  - [ADR 0022 — Reveila Core Kotlin Multiplatform](./ADR/0022%20Reveila%20Core%20Kotlin%20Multiplatform.md)
  - [ADR 0023 — Agentic AI Runtime Fabric and Sovereign Governance](./ADR/0023%20Agentic%20AI%20Runtime%20Fabric%20and%20Sovereign%20Governance.md)
  - [ADR 0025 — Credential Management and Injection Architecture](./ADR/0025%20Credential%20Management%20and%20Injection%20Architecture.md)
  - [ADR 0026 — Reveila Runtime Cluster Architecture](./ADR/0026%20Reveila%20Runtime%20Cluster%20Architecture.md)
  - [ADR 0027 — Adaptive Multi-Platform UI, Live Browser & Cluster Patch Server](./ADR/0027%20Adaptive%20Multi-Platform%20UI%2C%20Live%20Browser%20%26%20Cluster%20Patch%20Server.md)

## 4. Technical Specifications & Diagrams
- `Technical Specifications/`: [Agency Perimeter](./Technical%20Specifications/Agency%20Perimeter.md) · [Agentic AI Showroom](./Technical%20Specifications/Agentic%20AI%20Showroom.md) · [Flight Recorder](./Technical%20Specifications/Flight%20Recorder.md)
- `Diagrams/`: Architecture SVGs, Mermaid diagrams, and [Physical Isolation Diagram](./Diagrams/Physical%20Isolation%20Diagram.md)

## 5. Published Guides & Go-To-Market (`Publish/` & `GTM/`)
- `Publish/`: [Platform Overview & Architecture](./Publish/Reveila%20Platform%20Overview%20%26%20Architecture.md) · [Developer Guide & Tutorials](./Publish/Reveila%20Developer%20Guide%20%26%20Tutorials.md) · [User Guide](./Publish/User%20Guide.md)
- `GTM/`: [Licensing](./GTM/Licensing.md) · [Marketing](./GTM/Marketing.md) · [Monetization](./GTM/Monetization.md)
