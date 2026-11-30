# Tools & Agentic Capabilities

## 1. Agentic Execution Loop (`AgenticFabric`)

- **Native LLM Tool Calling**: All prompts (including multi-step web tasks and website sign-ins) flow natively through `AgenticFabric.executeAgenticLoop` with strict canonical JSON output (`Constants.AI_STATUS_TOOL_CALL` = `"TOOL CALL"`, `FINAL_ANSWER`, `ESCALATE`).
- **Chat Hygiene**: Intermediate `TOOL CALL` JSON envelopes and raw `=== BROWSER SNAPSHOT ===` dumps are suppressed from user-facing chat bubbles; browser takeover `ESCALATE` pauses persist a concise assistant note so chat history never appears blank.
- **Pause & Auto-Resume**: When a workflow pauses for human browser verification (`PausedBrowserContinuation`), returning browser control automatically resumes the paused multi-step workflow via `AgenticFabric.resumeAfterBrowserTakeoverJson()`.

## 2. Core Built-In Tools (`reveila:ext`)

| Tool Name | Purpose | Approval / Governance Policy |
| :--- | :--- | :--- |
| `virtual_browser` | Live web navigation, search, clicking, typing, login autofill, and form submission | Read-only browsing (`navigate`, `search`, `click`, `type`, `back`, `reload`, `snapshot`) auto-allowed; gates missing-credential `login` and final `submit` |
| `workflow_plan` | 1-based multi-step task checklist (`create`, `advance`, `complete`, `fail`) with single active `IN_PROGRESS` step invariant | Auto-allowed; stale active plans cleared on startup |
| `user_profile` | Reusable non-secret per-user/per-tenant form profile (`get`, `save`, `ask_user`); rejects password/secret keys | `ask_user` pauses with an interactive `USER_INPUT` card and auto-reuses saved answers on future forms |
| `password_manager` | Encrypted domain credential storage with strict secret blinding (plaintext passwords never enter LLM prompts, logs, or chat) | Prompts for credentials only when missing for a target domain |
| `terminal` | Sandboxed shell command execution with live output streaming | Requires explicit user approval (with optional script editing) |
| `file_download` | Resumable file download manager with storage checks and live progress | Requires user approval |
| `knowledge_vault` | Local RAG folder indexing and semantic search over user documents | Auto-allowed (respects pinned folder scope) |

## 3. Live Browser Architecture (`LiveBrowserDriver`)

`VirtualBrowser` delegates live JS-rendered pages to a platform `LiveBrowserDriver` executing shared `LiveBrowserJsScripts` (Shadow DOM/iframe traversal, React 18 `_valueTracker` + `execCommand('insertText')` fill, clickable submit discovery across `button`/`a`/`span`/`div`/`img`, and `alreadySignedIn` detection):

- **Android (`AndroidLiveBrowserDriver`)**: Shared Chromium `WebView` (`CookieManager` synchronized with UI `PlatformLiveWebView.android.kt`).
- **Desktop & Headless Server (`HeadlessChromiumDriver`)**: Pure-JVM Chrome DevTools Protocol (CDP) driver over Java 17 `HttpClient` + `WebSocket` using the OS-installed Chrome/Edge/Chromium with an isolated `--user-data-dir` profile (`~/.reveila/aegin-home/browser-runtime/cdp-profile`):
  - **Zero bundled Chromium** and **zero Chromium CVE patching burden** (OS updates Edge/Chrome automatically).
  - Streams live `Page.captureScreenshot` PNG previews into Aegin Desktop while AI controls the browser.
  - On human takeover, hands off seamlessly to a **real visible Edge/Chrome window** on the same profile; **closing the browser window** (or clicking *Return Control to AI*) flushes cookies and automatically returns control to the AI.
- **Static HTTP / RSS Fallback**: Used automatically when no browser binary is present, with JS-stub detection in `VirtualBrowser.search()` falling through to Google News RSS / Bing News RSS / DuckDuckGo.
