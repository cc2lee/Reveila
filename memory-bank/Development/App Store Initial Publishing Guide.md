# Aegin — Initial Manual Publishing Guide (Google Play & Microsoft Store)

> **Why one manual release first?**  
> Both Google Play Console and Microsoft Partner Center require a human account owner to create the initial app listing, complete identity/tax/content declarations, and upload the first signed package once. **After this one-time setup, all future updates can be published automatically via Gradle / CI.**

---

## Part 1: Google Play Store (Android)

### Step 1: Create Your Release Signing Keystore (One-Time)
Run in PowerShell from `C:\IDE\Projects\Reveila-Suite` (save the keystore & passwords securely in a password manager — **never commit them to Git**):
```powershell
keytool -genkey -v -keystore C:\keys\aegin-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias aegin
```
Add these lines to your git-ignored `local.properties` at the repo root:
```properties
aegin.keystore.file=C:/keys/aegin-release.jks
aegin.keystore.password=YOUR_KEYSTORE_PASSWORD
aegin.key.alias=aegin
aegin.key.password=YOUR_KEY_PASSWORD
```

### Step 2: Build the Signed Release App Bundle (`.aab`)
```powershell
.\gradlew.bat :apps:Aegin:bundleRelease -PaeginVersionCode=1 -PaeginVersionName=1.0.0
```
Output file:
`apps\Aegin\build\outputs\bundle\release\Aegin-release.aab`

### Step 3: Create the App in Google Play Console
1. Sign in to [Google Play Console](https://play.google.com/console) → **Create app**.
2. Fill in:
   - **App name:** `Aegin`
   - **Default language:** English (United States)
   - **App or game:** App · **Free or paid:** Free
3. Complete the **App Content** declarations (Dashboard → *Policy and programs → App content*):
   - **Privacy Policy URL:** Link to your hosted Reveila/Aegin privacy policy.
   - **Data Safety:** Declare that local on-device AI & Knowledge Vault data stays on-device; optional user-configured cloud LLM API keys/prompts are sent only to the provider chosen by the user.
   - **Foreground Service (`dataSync`):** Explain that Aegin uses `FOREGROUND_SERVICE_DATA_SYNC` for resumable on-device GGUF model downloads and scheduled background tasks.
   - **All Files Access (`MANAGE_EXTERNAL_STORAGE`):** Either justify local Knowledge Vault document scanning across user-selected folders, or plan a quick follow-up to migrate to Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`).
   - **AI-Generated Content:** Confirm Aegin provides on-device/cloud AI chat with user governance guardrails and reporting/controls.
   - **Target Audience & Content Rating:** Complete the IARC questionnaire.

### Step 4: Upload Store Listing & GTM Artworks
Go to **Grow → Store presence → Main store listing**:
- **Short description (≤ 80 chars):**  
  `Private on-device AI companion, Knowledge Vault & smart multi-model workspace.`
- **Full description:** Copy/trim from `memory-bank/GTM/Marketing.md` (Section 1 & 2).
- **App Icon (512×512 PNG):** Upload Aegin icon.
- **Feature Graphic (1024×500 PNG):** Upload `distribution/store-assets/google-play/feature_graphic_1024x500.png`.
- **Phone Screenshots (1080×1920 PNG):** Upload all 6 in order from `distribution/store-assets/google-play/`:
  1. `01_hero_offline.png`
  2. `02_knowledge_vault.png`
  3. `03_declarative_tasks.png`
  4. `04_governance.png`
  5. `05_cluster.png`
  6. `06_self_healing.png`

### Step 5: Upload First Release to Internal Testing Track
1. Go to **Testing → Internal testing → Create new release**.
2. Enable **Play App Signing** when prompted (Google manages the app signing key while your keystore becomes your upload key).
3. Upload `apps\Aegin\build\outputs\bundle\release\Aegin-release.aab`.
4. Add release notes → **Save → Review release → Start rollout to Internal testing**.
5. Add your own email as a tester, install from Play Store, and verify!

### Step 6: Enable Automated Publishing for All Future Releases
1. In Google Cloud Console (linked to Play Console), create a **Service Account** → grant **Release Manager** role in Play Console (*Users and permissions*) → download JSON key (e.g., `C:\keys\aegin-play-service-account.json`).
2. Add to `local.properties`:
   ```properties
   aegin.play.serviceAccountJson=C:/keys/aegin-play-service-account.json
   ```
3. **Future automated publish command (we can run this for you):**
   ```powershell
   .\gradlew.bat :apps:Aegin:publishReleaseBundle -PaeginVersionCode=2 -PaeginVersionName=1.0.1 -PaeginPlayTrack=internal -PaeginPlayReleaseStatus=COMPLETED
   ```

---

## Part 2: Microsoft Store (Windows 11 Desktop)

### Step 1: Register & Reserve App Name in Microsoft Partner Center
1. Sign in to [Microsoft Partner Center](https://partner.microsoft.com/dashboard) (Windows & Xbox developer account).
2. Click **Create a new app** → reserve the name **`Aegin`** (or `Aegin by Reveila`).

### Step 2: Build the Windows Desktop Release Distributable
Run from `C:\IDE\Projects\Reveila-Suite`:
```powershell
.\gradlew.bat :apps:Aegin:createReleaseDistributable
```
*(Note: `jdk.compiler` is now included in `apps/Aegin/build.gradle.kts`, so in-process Java Plugin Forge works out of the box in the packaged Windows app.)*
- Smoke-test the generated executable in `apps\Aegin\build\compose\binaries\main-release\app\Aegin\Aegin.exe`.

### Step 3: Package Installer (MSIX or Signed MSI/EXE)
Microsoft Store accepts two Windows packaging options:
- **Option A — MSIX (Recommended for Store-managed updates & zero SmartScreen friction):**
  1. Install **MSIX Packaging Tool** from Microsoft Store (or use Windows SDK `makeappx.exe`).
  2. Package the `apps\Aegin\build\compose\binaries\main-release\app\Aegin\` folder into `Aegin_1.0.0.0_x64.msix` using the exact **Package/Identity/Name** and **Publisher** shown in Partner Center (*Product identity*).
  3. *(Note: Microsoft Store signs `.msix` packages automatically during submission—no paid EV cert required for Store MSIX!)*
- **Option B — Win32 `.msi` / `.exe` (via `.\gradlew.bat :apps:Aegin:packageReleaseMsi`):**
  1. Sign the `.msi` with a code-signing certificate (`signtool.exe`), host it on an HTTPS URL (e.g., GitHub Releases), and provide the URL in Partner Center.

### Step 4: Upload Store Listing & GTM Artworks in Partner Center
1. Start your initial submission → **Store listings → English (United States)**:
   - **Description:** Copy from `memory-bank/GTM/Marketing.md`.
   - **Desktop Screenshots (`1920×1080` PNG):** Upload all 5 in order from `distribution/store-assets/microsoft-store/`:
     1. `01_desktop_hub.png`
     2. `02_plugin_forge.png`
     3. `03_governance_tasks.png`
     4. `04_cluster_fleet.png`
     5. `05_self_healing.png`
   - **Privacy Policy URL** & **Age Rating** questionnaire.
2. Upload your `.msix` package (or Win32 installer URL) under **Packages**.
3. Click **Submit to the Store**.

### Step 5: Enable Automated Publishing for All Future Windows Releases
1. In Microsoft Partner Center (*Account settings → User management → Microsoft Entra applications*), register an Entra ID app and grant it **Manager** permission on Aegin, then record:
   - `MS_STORE_TENANT_ID`, `MS_STORE_CLIENT_ID`, `MS_STORE_CLIENT_SECRET`, `MS_STORE_APP_ID`.
2. With those credentials configured in GitHub Actions / local env, we can automate future Windows Store submissions via the **Microsoft Store Submission REST API (`msstore-cli`)**!

---

## Part 3: Ready-to-Paste App Store Introductions & Listing Copy

### Google Play Store — Copy & Paste

- **App Name (≤ 30 chars):**  
  `Aegin — Private AI Companion`

- **Short Description (78 / 80 chars):**  
  `Private on-device AI companion, Knowledge Vault & smart multi-model workspace.`

- **Full Description (ready to paste, ~1,650 / 4,000 chars):**
  > **Your AI doesn’t need a passport. Or a signal.**
  >
  > **Aegin** (powered by Reveila) is your sovereign, private AI workspace and companion—built to run fast on-device AI offline, automatically route tasks to the best performance-cost model, and keep your documents, credentials, and rules strictly under your control.
  >
  > **WHY AEGIN?**
  >
  > • **Offline-First On-Device AI ("Flight Mode" Ready)**  
  > Download and run local GGUF models directly on your phone at \$0 per token. Chat, summarize, and search your personal Knowledge Vault even with zero internet connection.
  >
  > • **Smart Multi-Model Auto-Router (No Vendor Lock-In)**  
  > Connect your preferred cloud or self-hosted AI providers alongside local models. Aegin automatically picks the right performance-cost model for each task—free local AI for everyday transforms and frontier models only when deep reasoning or live web research is needed.
  >
  > • **Sovereign Knowledge Vault**  
  > Index your local PDFs, notes, and folders on-device and ask questions with grounded citations—without uploading your private files to third-party clouds.
  >
  > • **Natural-Language Tasks & Reminders (Deterministic & Zero-Token)**  
  > Schedule exact date/time reminders and repeatable automations in plain English. Lock repeatable workflows into deterministic zero-LLM steps for 100% consistent execution.
  >
  > • **Standing Instructions That Actually Stick**  
  > Tell Aegin your preferences and rules once—they persist across sessions and sync across your paired devices.
  >
  > • **Unified Phone + Desktop Cluster**  
  > Pair Aegin Mobile with Aegin Desktop or your private home server over encrypted LAN/Tailscale to tap into your PC's GPU power while keeping your phone light and battery-friendly.
  >
  > • **Zero-Trust Governance & Instant Kill Switch**  
  > Protect API keys and logins in a blind credential vault, review sensitive actions with Human-in-the-Loop approval cards, audit every step, and stop any task instantly with the Kill Switch.

- **Release Notes (`v1.0.0`, ≤ 500 chars):**
  > Welcome to Aegin v1.0.0!
  > • Private on-device GGUF inference + Smart Multi-Model Auto-Router
  > • Local Sovereign Knowledge Vault with cited answers
  > • Natural-language reminders & deterministic zero-LLM tasks
  > • Standing instructions, Zero-Trust Password Vault & Kill Switch
  > • Encrypted Mobile ↔ Desktop Cluster pairing

---

### Microsoft Store (Windows 11 Desktop) — Copy & Paste

- **App Name:**  
  `Aegin by Reveila`

- **Short Description (≤ 200 chars):**  
  `A sovereign AI workspace & self-improving agent studio for Windows—combining free local GPU inference, smart multi-model routing, private Knowledge Vault, and hot-loaded plugins.`

- **Full Description (ready to paste):**
  > **One AI Intelligence Hub. Best Model for Every Task — Automatically.**
  >
  > **Aegin for Windows** (powered by the Reveila runtime fabric) is a sovereign AI workspace and extensible agent studio engineered for power users, developers, and teams who want full ownership of their intelligence, data, and AI spend.
  >
  > **KEY CAPABILITIES**
  >
  > • **Free Local GPU Inference + Smart Auto-Router**  
  > Run local GGUF models directly on your Windows PC GPU/CPU at \$0 token cost, or connect your preferred cloud and self-hosted LLMs. Aegin’s Smart Auto-Router chooses the optimal performance-cost model for every prompt automatically—with zero vendor lock-in.
  >
  > • **Self-Improving Plugin Forge (Natural Language → Hot-Loaded Plugins)**  
  > Need a capability that doesn’t exist yet? Enable the opt-in Plugin Forge and describe what you need in plain English. Aegin synthesizes, security-audits, compiles in-process, smoke-tests, and presents a 1-click Approval Card to hot-load new Reveila plugins with zero restart.
  >
  > • **Sovereign Knowledge Vault**  
  > Point Aegin at your local documents, PDFs, and project folders to search, analyze, and synthesize answers locally—your private files never leave your machine.
  >
  > • **Deterministic Declarative & Hybrid Tasks**  
  > Create recurring automations and scheduled checks in plain English. Run repeatable API, CSV, JSON, math, and alert workflows with 0 LLM tokens and 100% consistency, invoking AI only when needed.
  >
  > • **Unified Multi-Device Cluster (Phone + Windows GPU + Server)**  
  > Pair your Android/iOS Aegin Mobile app with your Windows PC as a Cluster Lead Node—giving your phone full access to your desktop GPU, plugins, and synced standing instructions with zero static IP required.
  >
  > • **Governed by Default**  
  > Built-in Zero-Trust Password Vault (blind `SEC:`/`REF:` injection), Human-in-the-Loop approval cards, Flight Recorder causal audit trail, and an instant Kill Switch.

- **Microsoft Store Key Features (Bullet List — up to 20 items, ≤ 200 chars each):**
  1. `Private on-device GGUF AI inference powered by your Windows PC GPU/CPU at $0 token cost`
  2. `Smart Multi-Model Auto-Router across local, self-hosted, and cloud LLMs with zero vendor lock-in`
  3. `Opt-in Self-Improving Plugin Forge: create, security-audit, compile, and hot-load custom plugins via chat`
  4. `100% local Sovereign Knowledge Vault for searching and chatting with PDFs, notes, and folders`
  5. `Deterministic Declarative & Hybrid scheduled tasks with zero-LLM execution and natural-language setup`
  6. `Pair Aegin Mobile (Android/iOS) to your Windows PC Lead Node over encrypted LAN or Tailscale`
  7. `Zero-Trust Password Vault, Human-in-the-Loop approvals, Flight Recorder audit logs, and instant Kill Switch`

- **Search Keywords / Tags (up to 7):**  
  `AI Assistant`, `Local LLM`, `Private AI`, `Knowledge Vault`, `AI Agents`, `Offline AI`, `Productivity`
