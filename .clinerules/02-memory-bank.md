# Reveila-Suite Memory Bank Rules

My memory resets between sessions. I rely on `memory-bank/` as the source of truth for Reveila-Suite architecture, decisions, and developer guides.

## 1. Tiered Reading (Save Tokens)
At the start of EVERY new task, read ONLY the **Core Index** files:
- `memory-bank/README.md` (overall map and navigation)
- `memory-bank/decisionLog.md` (current status of architectural decisions and ADR inventory)

Do NOT read all files in `memory-bank/` upfront. Load files from the **On-Demand** folders ONLY when relevant to the current task:
- `memory-bank/ADR/` — Numbered Architecture Decision Records (`0001+`, pattern `NNNN *.md`). Check `memory-bank/decisionLog.md` for the current list and status; read only the specific ADRs touched by the task.
- `memory-bank/Architecture/` — Current consolidated architecture guides:
  - `Database & Configuration Guide.md`
  - `Platform Architecture & Project Structure.md`
  - `Tools & Agentic Capabilities.md`
  - `Unified Cluster Deployment Architecture.md`
- `memory-bank/Development/` — Build, plugin, UI theme, and publishing guides (`Build and Run Guide.md`, `Plugin Development.md`, `UI Theme & Adaptive Layout Guide.md`, `App Store Initial Publishing Guide.md`).
- `memory-bank/Diagrams/` — `.mmd`, `.svg`, and diagram docs (read only when editing or referencing visuals).
- `memory-bank/GTM/` & `memory-bank/Publish/` — Licensing, monetization, marketing, and external guides (skip during pure coding tasks unless explicitly requested).
- `memory-bank/Archive/` — **Skip / do not read unless explicitly requested.**

## 2. Co-Editing Guardrails (Shared with Antigravity)
- Do NOT rename, delete, move, or renumber files in `memory-bank/` unless explicitly asked and confirmed in a Plan.
- Keep all numbered ADRs (`NNNN *.md`) in `memory-bank/ADR/` to preserve a contiguous sequence, even when marked `Status: Superseded by ADR XXXX`. Use `memory-bank/Archive/` only for non-ADR obsolete or duplicate documents.
- Do NOT rename files (even for typos) or trim verbose sections/transcripts inside existing ADRs without explicit approval in the current task.

## 3. Updates & Path Sync
When asked to **update memory bank**:
- Update `memory-bank/decisionLog.md` for new or superseded decisions.
- Update the matching file in `memory-bank/Architecture/` or `memory-bank/Development/` if implementation details changed.
- Keep `memory-bank/README.md` in sync if new files are added.

Whenever a new ADR is added:
- Name it using the next sequential 4-digit number (`NNNN <Title>.md`) after the highest number currently in `memory-bank/ADR/`.
- Add its entry and status to `memory-bank/decisionLog.md` and `memory-bank/README.md` (no need to edit `.clinerules/02-memory-bank.md` for routine new ADRs).

Whenever folders or non-ADR files inside `memory-bank/` are created, moved, renamed, or archived:
- Immediately update `.clinerules/02-memory-bank.md` so all listed paths and folder names match the actual directory structure.
