# Aegin UI Localization Rule (No Inline Display Strings)

## Core Requirement
- All end-user-facing display text in Compose Multiplatform / UI components under `apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/` MUST use `UiText` from `apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/i18n/UiText.kt`.
- Aegin supports live switching between **English** and **Mandarin** without restarting the app. Externalizing all UI text through `UiText` is mandatory to preserve instant recomposition on locale change.

## Prohibited Inline Strings
- Do NOT hardcode user-facing English or Mandarin string literals inside:
  - `Text(...)`
  - `title = ...`, `label = ...`, `placeholder = ...`, `supportingText = ...`
  - `contentDescription = ...`
  - Dialogs, snackbars, toast messages, validation errors, and empty-state banners

## Allowed String Literals
- `Log.*` and debug/diagnostic messages
- Internal telemetry keys and analytics event names
- Protocol, serialization, and JSON field names
- `UiText` resource/key identifiers and test assertions

## Workflow Rule
- Whenever you add or modify UI copy, update `UiText.kt` (and its backing English/Mandarin entries) in the same change.
- Before finishing a UI task, verify no new inline display literals were introduced under `apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/`.
