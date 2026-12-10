# ADR 0031: Self-Healing Runtime (AI Log Watcher & Guarded Hot-Patching)

**Status:** Accepted  
**Date:** December 2026  
**Deciders:** Charles Lee (Founder & Chief Architect)

---

## 1. Context & Problem Statement

In real-world deployments, custom plugins and scheduled declarative tasks inevitably encounter runtime failures (upstream API schema changes, edge-case divide-by-zero/null errors, regex mismatches). Ordinary users cannot read stack traces or manually patch code.

**Goal:** Enable Reveila + Aegin to watch runtime errors from forged plugins and declarative tasks, diagnose root causes with AI, verify patches in isolation (6-gate `PluginForgeService` audit+compile+smoke-test for Java plugins; `DeclarativeTaskInterpreter` dry-run for declarative tasks), and apply zero-downtime hot-patches with 1-tap user approval (or autonomously when opted in).

---

## 2. Decision

### 2.1 Configuration Toggles (`reveila.properties` — Safe-by-Default)
```properties
ai.self.heal.enabled=false
ai.self.heal.mode=USER_APPROVAL    # USER_APPROVAL | AUTONOMOUS
ai.self.heal.error.threshold=1
ai.self.heal.max.incidents=100
```

### 2.2 Architecture & Guardrails
- **`SelfHealingService` (`:reveila:ext` `commonMain`):** Deduplicated incident tracking (`DETECTED` → `PATCH_READY` → `HEALED` / `REJECTED` / `FAILED`), forensic logging to `FlightRecorder`, and verified patch staging:
  - **Java Forged Plugins:** Every patch passes `PluginForgeService` (static security audit, in-process JDK `javac`, isolated `URLClassLoader` smoke test) before reaching `PATCH_READY`.
  - **Declarative / Hybrid Tasks:** Every step patch is dry-run verified in `DeclarativeTaskInterpreter` before reaching `PATCH_READY` (works identically on Android, iOS, Desktop, and Server).
- **Automatic Failure Hook:** `AutonomousAgent` automatically reports declarative/hybrid task failures to `SelfHealingService` when `ai.self.heal.enabled=true`.
- **AI Tooling (`self_heal`):** Registered in `ReveilaToolCoordinator` & `AgenticFabric` (with a conditional 1-line prompt hint emitted only when enabled).
- **Server REST API (`/api/heal/**`):** Exposed identically on `:server:ktor` and `:spring:core` via `ServerApiHandlers`.
- **Aegin UI (`SelfHealingSettingsCard`):** Master toggle, `Ask Me` / `Autonomous` mode chips, incident counters, error + AI diagnosis display, expandable patch code inspection, and 1-tap **`Approve & Hot-Patch`** / **`Reject`** controls.
