# ADR 0027 — Adaptive Multi-Platform UI, System-Browser CDP & Cluster Patch Server

- **Status:** Accepted
- **Date:** 2026-11-30

## Context
As Aegin became the unified Kotlin Multiplatform client across Android, Desktop, iOS, and Web (WasmJS):
1. Single-column mobile layouts stretched awkwardly across wide Desktop monitors (`1024dp+`).
2. Static HTTP browsing on Desktop hit HTTP `403` / Cloudflare JS challenges, while bundling an embedded Chromium engine (KCEF) added ~150 MB of installer bloat and ongoing Chromium CVE patching liability.
3. Maintaining legacy `web/vue-project` and `apps/expo` frontends duplicated UI effort and created stale npm/React Native maintenance debt.
4. Cluster deployments needed a secure, LAN-friendly way to distribute signed Aegin updates without every node pulling binaries from the public internet.

## Decisions
1. **Width-Driven Adaptive Layout (`AeginAdaptiveLayout.kt`)**:
   - Drive layout transitions dynamically from `BoxWithConstraints` (`COMPACT < 600.dp`, `MEDIUM 600–839.dp` Navigation Rail, `EXPANDED >= 840.dp` Permanent Side Drawer with live Spaces switcher) and cap readable content widths (`760–880.dp`) inside full-bleed backgrounds.
2. **System Chrome/Edge via CDP (`HeadlessChromiumDriver`)**:
   - Replace KCEF on Desktop with a pure-JVM Chrome DevTools Protocol driver over Java 17 `HttpClient` + `WebSocket` sharing an isolated `--user-data-dir` profile (`~/.reveila/aegin-home/browser-runtime/cdp-profile`).
   - Stream live `Page.captureScreenshot` PNG previews into Aegin during AI control; hand off to a real visible Chrome/Edge window during human takeover; automatically return control to AI when the user closes the browser window (or clicks *Return Control to AI*).
   - Offload 100% of Chromium security patching to the host OS (Windows/macOS/Linux).
3. **Retire `web/vue-project` & `apps/expo`; Serve Aegin WasmJS from Server**:
   - Remove `web/vue-project` and `apps/expo` completely.
   - Package `:apps:Aegin:wasmJsBrowserDistribution` into `spring:core` (`classpath:/static/`) and support `<systemHome>/web-ui/` serving on `DesktopClusterHttpServer`.
4. **Cluster Lead as Signed Patch Server**:
   - Serve `GET /api/cluster/updates/manifest` and `GET /api/cluster/updates/files/{fileName}` on `DesktopClusterHttpServer` backed by `ClusterPatchRepository` (`<systemHome>/updates/`).
   - Sign manifests with **Ed25519** (excluding `downloadUrl` from the canonical payload so LAN URL rewriting preserves upstream signatures) and verify **SHA-256** on every downloaded artifact.

## Consequences
- Single Compose Multiplatform UI codebase across Android, Desktop, iOS, and Server Web UI.
- Zero bundled Chromium binaries and zero third-party browser patching burden across all platforms.
- Fast, cryptographically verified LAN/air-gapped patch distribution from the Cluster Lead.
