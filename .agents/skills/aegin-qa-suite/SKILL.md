---
name: aegin-qa-suite
description: >-
  Runs the complete Aegin / Reveila 3-tier end-to-end QA test suite (Tier 1 deterministic
  JVM golden & regression scenarios, optional Tier 2 live DeepSeek canary, and Tier 3
  Android emulator build/install, UI smoke test, crash/ANR logcat audit, and visual
  screenshot inspection). Activate whenever the user asks to run the QA suite, E2E tests,
  regression tests, or `aegin-qa-suite`.
---

# Aegin End-to-End QA Suite (`aegin-qa-suite`)

Use this skill whenever the user asks to run the complete Aegin test suite, verify a release build, or check for regressions.

## Quick Reference

The master runner script lives at:
- `scripts/aegin-e2e-suite.ps1`

### Test Tiers
1. **Tier 1 — Deterministic Engine & Regression Scenarios (JVM, \$0 cost)**
   - `com.reveila.ai.AeginGoldenE2EScenarioTest` (protocol JSON leak stripping, legacy pinned-tool config upgrades, browser Request Blocked/Access Denied takeover detection, governance approval normalization, `AgentSession` chat memory retention under tool calls)
   - `com.reveila.ai.SpaceConversationPersistenceTest` (multi-space persistence, sliding window compaction, cloud multi-tool history retention, archive log rotation)
   - `com.reveila.ai.AgenticFabricGovernanceTest` (context reset watermark, benign vault read guidance)
   - `com.reveila.tools.tasks.ParallelTaskToolTest` (parallel fan-out/fan-in orchestration)
   - `com.reveila.tools.GenericAndDynamicToolsTest` (`http_client`, `data_analyzer`, `tool_connector`, `get_tools_for`)
2. **Tier 2 — Live DeepSeek Canary (Optional)**
   - `com.reveila.ai.AeginLiveCanaryTest` (pass `-IncludeLiveCanary` when `DEEPSEEK_API_KEY` is configured)
3. **Tier 3 — Android Emulator E2E Smoke & Visual Inspection**
   - Builds and installs `:apps:Aegin:installDebug --no-daemon` on `emulator-5554` (skip rebuild with `-SkipBuild` if APK is already up to date)
   - Launches `com.reveila.aegin.debug`, drives the unified multi-line composer & `+` attach menu, captures screenshots into `build/qa-reports/<timestamp>/`, and scans `adb logcat` for `FATAL EXCEPTION`, `SIGSEGV`, or `ANR in com.reveila.aegin`.

## Execution Procedure

1. **Run the suite** from the repository root (`c:\IDE\Projects\Reveila-Suite`):
   ```powershell
   # Standard full run (Tier 1 + Tier 3 on emulator-5554):
   pwsh -File .\scripts\aegin-e2e-suite.ps1

   # Fast re-run if APK was already installed:
   pwsh -File .\scripts\aegin-e2e-suite.ps1 -SkipBuild

   # Full run including Tier 2 Live DeepSeek Canary:
   pwsh -File .\scripts\aegin-e2e-suite.ps1 -IncludeLiveCanary

   # JVM-only run (when emulator is not running):
   pwsh -File .\scripts\aegin-e2e-suite.ps1 -SkipAndroid
   ```
   Always use `--no-daemon` for Gradle (already built into the script) to avoid Android emulator ANRs from host RAM/CPU contention.

2. **Visually inspect captured screenshots** (mandatory whenever Tier 3 runs):
   - Use `read_file` on `01_home_launch.png` and `02_composer_and_attach_menu.png` in the `build/qa-reports/<timestamp>/` directory printed by the script.
   - Check explicitly for:
     - Raw JSON envelopes (`{"status": "COMPLETED"`, `"confidence-score"`) leaking into chat bubbles
     - Missing/wiped prior chat turns
     - Overlapping controls, broken icons, or clipped menus
     - `"System UI isn't responding"` or crash dialogs

3. **Report results**:
   - Summarize PASS / FAIL / SKIP for each tier, link any failing test or `crash_logcat.txt`, and highlight any visual defects observed in the screenshots.
   - If a new bug is discovered during QA, add a deterministic regression test to `AeginGoldenE2EScenarioTest.kt` before closing the fix.
