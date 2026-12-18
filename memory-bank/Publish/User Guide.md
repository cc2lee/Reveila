# 📘 Reveila-Suite & Aegin App — User Guide

Welcome to **Reveila-Suite** and the **Aegin App**, your sovereign AI assistant and autonomous task platform. This guide walks you through initial setup, pairing Mobile & Desktop/Server devices, everyday Assistant chat workflows, standing instructions, reminders & recurring tasks, private document analysis, and connecting communication apps (Microsoft Teams, WhatsApp, Slack, Email).

---

## 1. Core Concepts at a Glance

| Feature | What It Does |
| :--- | :--- |
| **Assistant Chat** | Your main natural-language interface. Ask questions, manage reminders/tasks, save standing rules, analyze files, or run tools—all in plain English. |
| **Spaces** | Separate workspaces (e.g., *Main Space*, *Work*, *Finance*, *Personal*). Each Space keeps its own conversation history, optional Space-specific instructions, and its own **Space Working Docs** folder. |
| **Standing Instructions** | Persistent rules the AI remembers on **every turn** until you change or remove them (e.g., *"Never include adult sexual topics"*, *"Always format tasks as a numbered list"*). |
| **Tasks & Reminders** | Background recurring tasks (daily, weekly, hourly, every 15 min) and exact date/time reminders that deliver proactive notifications. |
| **Knowledge Vault (Reference Library)** | Your curated, **read-only** library of authoritative reference documents (policies, contracts, manuals, specs, records) that Aegin searches on demand without modifying them. |
| **Space Working Docs** | Per-Space active source inputs (statements, receipts, drafts, attachments) stored in `Documents/Reveila-Working/<space>/` so temporary work never pollutes your Reference Library. |
| **AI Memory (AI Generated Docs)** | Aegin's dedicated read/write folder (`Documents/Reveila-Memory`) for summaries, drafted docs, exports, and personal info you ask Aegin to remember permanently. |
| **Connected Channels** | Bidirectional integration with **Microsoft Teams**, **WhatsApp**, **Slack**, and **Email**—chat with Reveila from those apps and receive reminders/summaries right back. |
| **Multi-Device Cluster** | Pair your mobile phone(s) with a Desktop or Server **Lead Node** so standing instructions and heavy compute workloads stay in sync while working offline-first. |

---

## 2. Deployment & Setup Options

Reveila uses one unified engine across all setups—start small and grow anytime without migrating data:

### Option A: Standalone (Single Phone or Desktop)
* **Best for:** Getting started immediately on one device with maximum privacy.
* **Default behavior:** `system.standalone=true` (zero LAN broadcasts, zero open ports—safe on public Wi-Fi).
* **Setup:**
  1. Launch the **Aegin** app (Desktop or Android).
  2. Open **Settings → Configure AI Providers** to set up an **On-Device Model** (choose from the built-in GGUF catalog or paste any custom Hugging Face / `.gguf` URL), a **Self-Hosted** model (LAN/VPN/Tailscale server like Ollama, LM Studio, or `llama-server`), or a **Cloud** provider (**OpenAI**, **Google Gemini**, **DeepSeek**, **Qwen**, or any custom OpenAI-compatible API).
  3. Start chatting in the **Assistant** tab (default mode is **Auto**).

### Option B: Multi-Device Cluster (Desktop / Home Lab / Cloud VM Lead + Mobile Edge)
* **Best for:** Keeping your phone light & battery-friendly while offloading 7B–14B local GGUF inference, Knowledge Vault indexing, proactive alerts, and background tasks to a Desktop PC, GPU Tower/Mac Mini, or Cloud VM—while syncing standing instructions across all your devices.

```
┌───────────────────────────────────────────────┐
│        Aegin Desktop / Server (LEAD)          │
│  ComputePower: MEDIUM / HIGH / SUPER          │
│  • Embedded HTTP Invoke Server (:8080)        │
│  • UDP LAN Discovery Responder (:41920)       │
│  • 7B–14B Local GGUF + Private Safety Guard   │
│  • Full Personal Knowledge Vault & Tasks      │
│  • Authoritative Standing-Instruction Hub     │
└──────────────────────▲────────────────────────┘
                       │
      1. Home Wi-Fi: Zero-Config UDP LAN Discovery (0 ms LAN)
      2. Away / 5G : Automatic Failover to Tailscale / Cloud URL
      3. Auth      : X-Reveila-Cluster-Token (256-bit shared secret)
                       │
┌──────────────────────┴────────────────────────┐
│     Aegin Mobile (Citizen EDGE_CLIENT)        │
│  ComputePower: LOW | canElectLeader: false    │
│  • Local DB + Offline-First Standing Rules    │
│  • Graceful local/cloud fallback if Lead is   │
│    asleep (never causes split-brain)          │
└───────────────────────────────────────────────┘
```

#### Networking Options (No Static IP Needed)
* **Same Home / Office Wi-Fi (Zero Setup):** Aegin Desktop runs a built-in UDP LAN discovery responder on port `41920`. When you tap **Scan Wi-Fi** (or reconnect after a DHCP IP change), Aegin Mobile broadcasts `AEGIN_DISCOVER_LEAD` and automatically resolves Desktop's current LAN IP.
* **Away From Home on 5G / External Wi-Fi (Recommended: Tailscale):**
  1. Install **Tailscale** (free for personal use) on both your Desktop PC and Android phone under the same account.
  2. Note your Desktop's private Tailscale IP or MagicDNS name (e.g., `http://100.x.y.z:8080` or `http://my-desktop.tailnet:8080`).
  3. Enter that URL in Aegin Desktop's **Optional Remote URL (Tailscale / Relay)** field before enabling Desktop Lead Mode.
  4. Aegin Mobile tries **Home Wi-Fi LAN first** for lowest latency and automatically fails over to your **Tailscale URL** whenever you are away on 5G.

#### Step-by-Step Cluster Pairing
1. **Host Cluster Lead (Aegin Desktop or Headless Server):**
   * Launch **Aegin Desktop** (`.\gradlew :apps:Aegin:run` or `Aegin.bat`)—or deploy `Reveila Server` (`node.runtime=server`, Spring Boot/Docker) on an always-on machine.
   * Open **Settings → Cluster & Node Connection**.
   * *(Optional, for away-from-home 5G access)* Enter your Tailscale, Relay, or HTTPS Cloud URL in **Optional Remote URL (Tailscale / Relay)**.
   * Click **Host Cluster Lead**. Desktop starts its HTTP server on port `8080`, starts UDP LAN discovery on `41920`, generates a 256-bit `cluster.secret`, and updates `configs/reveila.properties`.
   * Click **Copy** next to the generated **Cluster Join Code**.
   * **Windows Firewall Note (One-Time):** If Windows Defender Firewall blocks incoming LAN connections from your phone, run PowerShell as Administrator to allow TCP `8080` and UDP `41920` on your **Private** network profile:
     ```powershell
     New-NetFirewallRule -DisplayName "Aegin Desktop Cluster HTTP" -Direction Inbound -Protocol TCP -LocalPort 8080 -Profile Private -Action Allow
     New-NetFirewallRule -DisplayName "Aegin Desktop LAN Discovery" -Direction Inbound -Protocol UDP -LocalPort 41920 -Profile Private -Action Allow
     ```
2. **Join Cluster from Aegin Mobile (Android Phone / Tablet):**
   * Open **Aegin Mobile** on the same Wi-Fi network (or on 5G with Tailscale / Cloud URL).
   * Go to **Settings → Cluster & Node Connection**.
   * Paste the **Cluster Join Code** into **Cluster Leader URL or Join Code** *(or tap **Scan Wi-Fi** to auto-discover Desktop's LAN URL)*.
   * Tap **Join Cluster**. Mobile registers as `EDGE_CLIENT` (`canElectLeader=false`, `computePower=LOW`) and status updates to **CLUSTER ACTIVE**.
3. **Disconnecting (Returning to Standalone):**
   * **Mobile:** Open **Settings → Cluster & Node Connection** → tap **Disconnect (Standalone)**.
   * **Desktop:** Tap **Leave Cluster** to stop the embedded HTTP listener and return to `system.standalone=true`.

### Option C: 24/7 Headless Server (Home Lab, Cloud VM, or Enterprise Fleet)
* **Best for:** Always-on availability, public HTTPS webhooks (WhatsApp/Teams/Slack), multi-user/multi-tenant teams, PostgreSQL storage, and serving the bundled **Aegin Web UI** directly from a browser.

#### Prerequisites
* **Java 21+** (JRE or JDK, e.g., Eclipse Temurin 21)
* **PostgreSQL 16** (or use the bundled `system-home/standard/bin/reveila-up.sh` / Docker Compose in `system-home/standard/infrastructure/`)

#### Step 1: Build or Copy Deployment Files
Build the default lightweight **Ktor** server JAR (zero Spring Boot, includes Reveila Core/Ext/RT and the bundled Aegin WasmJS Web UI), or build the optional **Spring Boot** Enterprise Security shell if you require built-in SAML 2.0 / AD / LDAP:
```bash
# Default lightweight Ktor server (zero Spring Boot)
./gradlew :server:ktor:shadowJar
# Optional Enterprise Spring Security shell (SAML 2.0 / Multi-Tenant OIDC / AD-LDAP)
./gradlew :spring:core:bootJar
# Optional: skip the Web UI for a faster server-only build
./gradlew :server:ktor:shadowJar -PskipWebUi=true
```
Create a deployment directory on the target server (e.g., `/opt/reveila`) and copy:
* `system-home/standard/libs/reveila-server-ktor.jar` (and optionally `reveila-server-spring.jar` for Enterprise SSO) → `/opt/reveila/libs/`
* `system-home/standard/configs/` → `/opt/reveila/configs/`
* `system-home/standard/models/manifest.json` → `/opt/reveila/models/manifest.json`
* *(Optional)* `system-home/standard/bin/` and `system-home/standard/infrastructure/` if using the included startup or PostgreSQL Docker Compose scripts.

#### Step 2: Configure `reveila.properties` & Database Credentials
Edit `/opt/reveila/configs/reveila.properties`:
```properties
node.runtime=server
server.host=ktor      # Default (set to `spring` to opt into Enterprise SAML 2.0 / AD-LDAP shell)
platform=java
REVEILA_DB_HOST=localhost
REVEILA_DB_NAME=reveila_db
```
Export your PostgreSQL credentials in your shell or systemd service unit:
```bash
export REVEILA_DB_USERNAME=admin
export REVEILA_DB_PASSWORD=your_secure_password
```

#### Step 3: Launch the Server
Use the provided launcher (`system-home/standard/bin/startup.sh` or `startup.bat`), which automatically selects `reveila-server-ktor.jar` or `reveila-server-spring.jar` based on `server.host` (or `REVEILA_HOST` env var), or run directly:
```bash
# Linux / macOS (default Ktor host)
java -Xms512m -Xmx2g \
  -Dsystem.home=/opt/reveila \
  -jar /opt/reveila/libs/reveila-server-ktor.jar
```
```powershell
# Windows (default Ktor host)
java -Xms512m -Xmx2g -Dsystem.home=C:\reveila -jar C:\reveila\libs\reveila-server-ktor.jar
```
* **Aegin Web UI:** `http://<server-ip>:8080/`
* **Health Check:** `http://<server-ip>:8080/health` (or `/actuator/health` when `server.host=spring`)
* **Custom Port:** Pass `-Dserver.port=9090` (or `SERVER_PORT=9090`).
* **Docker Alternative:** Launch via `system-home/standard/infrastructure/docker-compose.standalone.yml`.

#### Running Local Models on a Headless Server (e.g., Qwen 4 `Qwen4-35B-A3B`)
Because the headless server is a pure JVM process (it does not bundle a native `llama-server` binary), run **`llama-server`** alongside it as a local inference sidecar on `127.0.0.1:8888`.

1. **Download the Runtime (`llama-server`) & GGUF Model:**
   * **Runtime:** Download the latest prebuilt archive for your OS/GPU (CUDA for NVIDIA, Vulkan, Metal for macOS, or CPU) from [ggml-org/llama.cpp Releases](https://github.com/ggml-org/llama.cpp/releases). Ensure the build supports `qwen4_moe` and `--lazy-mode`.
   * **Model Weights (GGUF):** Download a quantized GGUF (not raw BF16 Safetensors) and place it in `/opt/reveila/models/`:
     * **Recommended (`Q4_K_M`, ~37.3 GB):** `https://huggingface.co/bartowski/Qwen4-35B-A3B-GGUF/resolve/main/Qwen4-35B-A3B-Q4_K_M.gguf?download=true`
     * **Smaller Alternative (`UD-IQ4_XS`, ~33 GB):** from `unsloth/Qwen4-35B-A3B-GGUF`
   * **Hardware Target:** 32–48 GB system RAM + 24 GB VRAM (or Apple Silicon 32–48 GB+ unified memory) and fast NVMe SSD for engram offloading.
2. **Start `llama-server`:**
   ```bash
   ./llama-server \
     -m /opt/reveila/models/Qwen4-35B-A3B-Q4_K_M.gguf \
     --host 127.0.0.1 \
     --port 8888 \
     --lazy-mode auto \
     -ngl 99 \
     -c 16384 \
     --parallel 1
   ```
   * `--lazy-mode auto` keeps Qwen 4's ~20B N-gram embedding table (engram) on SSD and loads entries on demand, substantially reducing RAM/VRAM usage.
   * `-ngl 99` offloads model layers to GPU (omit or lower for CPU-only or partial offload).
3. **Connect Reveila to `llama-server`:**
   Configure via the Aegin Web UI (**Settings → AI Models**) or `/opt/reveila/configs/settings/llm.json`:
   * **Recommended — Self-Hosted OpenAI-Compatible Provider** *(lets `llama-server` apply Qwen 4's native chat template & tool calling)*:
     * **Type:** `Self-Hosted` | **Provider:** `OpenAI`
     * **Endpoint:** `http://127.0.0.1:8888/v1/chat/completions`
     * **Model:** `Qwen4-35B-A3B-Q4_K_M.gguf`
     * Set `"ai.worker.llm"` to this provider's name (or `"Auto"`).
   * **Alternative — Built-in `On-Device Model` Entry:**
     * `configs/settings/llm.json` already points `"On-Device Model"` to `http://127.0.0.1:8888/completion`. Update `"Model"` to `"Qwen4-35B-A3B-Q4_K_M.gguf"` and `"ai.worker.llm"` to `"On-Device Model"`.

### Cluster Configuration Reference (`configs/reveila.properties`)
When Cluster Mode (Option B or Option C as Lead) is enabled, Aegin manages these keys automatically:

| Property | Desktop / Server Lead | Mobile Citizen (`EDGE_CLIENT`) |
| :--- | :--- | :--- |
| `app.edition` | `individual` \| `enterprise` | `individual` \| `enterprise` |
| `node.runtime` | `desktop` (embedded HTTP) \| `server` (Spring Boot) | `mobile` |
| `system.standalone` | `false` *(safe default `true` before joining)* | `false` *(safe default `true` before joining)* |
| `cluster.leader.url` | `http://<lead-lan-ip>:8080` | `http://<lead-lan-ip>:8080` |
| `cluster.leader.fallback.urls` | *(empty)* | `http://<tailscale-or-cloud-url>:8080` *(optional)* |
| `cluster.role` | `GENERAL` / `LEADER` | `EDGE_CLIENT` |
| `cluster.can.elect.leader` | `true` | `false` |
| `cluster.node.compute.power` | `AUTO` *(derived from RAM + detected GPU/VRAM)* | `LOW` |
| `cluster.secret` | `<256-bit shared token>` | `<same 256-bit shared token>` |
| `reveila.tenant.id` | `default-tenant` *(or org tenant ID)* | `<same tenant ID>` |

---

## 3. Using the Assistant Chat

The **Assistant** tab is your universal control plane. You do not need to learn special commands—just write naturally.

### Choosing an AI Model (Top-Left Model Selector Dropdown)
Tap the **Model Pill** in the top-left corner of the Assistant screen to switch models instantly. The dropdown shows **Auto**, only your **configured & ready models** from `llm.json` with universal location icons, and a **`Configure Models...`** shortcut at the bottom:

* **Auto (Recommended):** Automatically picks the best configured model for each prompt—prioritizing **On-Device** first (Microchip/CPU icon), then **Self-Hosted** (Desktop Computer icon), then **Cloud** (Cloud icon) based on capability, cost, speed, and reliability. If no On-Device GGUF model is installed, Auto seamlessly falls back to a capable Cloud or Self-Hosted model.
* **Direct Model Selection:** Choose any configured **On-Device**, **Self-Hosted**, or **Cloud** model directly. The top-left pill updates its icon and label to match the active model.
* **Live Controls & Auto-Scroll:** All chat spaces (`Home`, `Email`, `Tasks`, and custom spaces) automatically scroll to your latest prompt, thinking status, and response. If on-device or cloud generation takes too long, tap the red **Stop (`■`)** button in the composer (or the **`■ Stop`** pill in the thinking row) to abort inference immediately.
* **Capability Mismatch Protection:** If you pick a model manually and send a task it doesn't support (e.g., Live Web Info on an offline On-Device model), Aegin alerts you with a dropdown of capable models (plus **Auto**) so you can **Switch & Send** in one tap.
* **Custom Capabilities & Hosting Type (`Settings → Configure AI Providers`):**
  * Toggle any off-device provider between **Cloud** and **Self-Hosted** right at the top of the edit form.
  * Cloud providers come with all **6 built-in capabilities** enabled by default, and you can add **custom capabilities** (e.g., `"Video Generation"`) via **`+ Add Custom Capability`** so specialized models are automatically matched when you ask for those tasks.
  * When switching **On-Device** GGUF models, choose whether to delete or keep previously downloaded `.gguf` files to manage storage, or expand **➕ Download Custom GGUF (Hugging Face / URL)** to download any new `.gguf` model directly by URL or `owner/repo/file.gguf` path.

### Organizing with Spaces
* Create Spaces for different areas of your life or work (e.g., *Work*, *Health*, *Taxes*).
* Conversations in *Work* never bleed into *Personal*.
* You can attach Space-specific standing instructions so the agent behaves differently in each Space (e.g., concise bullet points in *Work*, casual tone in *Personal*).

### Attaching Photos, Audio, Video & Files (Multi-LLM Specialist Orchestration)
You can attach images, voice memos, videos, or documents directly to any Assistant prompt. Because different LLMs excel at different modalities, Reveila uses a **"Conductor + Specialists"** workflow:

* **Main Worker LLM (Conductor):** Plans the task, preserves your Space history and standing instructions, delegates media sub-tasks to the best specialist, and writes one unified final response.
* **Per-Capability Specialists:** In **Settings → AI Models (Capability Routing)**, you can assign your preferred model per modality (or leave it on **Auto**):
  * **Vision (Photos & Screenshots):** e.g., Gemini, GPT-4o, or a local VLM.
  * **Image Generation:** e.g., Imagen, GPT-Image, or a local image model.
  * **Audio Transcription (STT):** e.g., On-device Whisper for private voice memos, or Cloud STT.
  * **Video Understanding:** e.g., Gemini native video analysis.
* **Automatic Pass-Through or Specialist Bridge:** If your active Worker LLM natively supports the attached media, Reveila sends it directly in one call. If your Worker LLM is text-only (such as a compact on-device model), Reveila automatically runs the configured Vision/Audio/Video specialist first and feeds its findings to the Worker LLM to finalize your answer.
* **Multi-Model Example:** *"Look at this photo of my living room, give me 3 redesign ideas as a numbered list, and generate a preview image of Option 1."* → Vision specialist analyzes the photo, your Main Worker plans the numbered list and calls the Image-Generation specialist, and then presents the combined result.

---

## 4. Standing Instructions (Persistent Agent Memory)

Standing instructions stay active across turns, sessions, Spaces, and synced devices until you edit or remove them.

### Managing Instructions in Natural Language
Just tell the Assistant directly—it uses the built-in `manage_instructions` tool:
* **Safety rules:**
  > *"Remember to never include adult sexual topics in your response."*
  > *(Safety rules are enforced both in the system prompt and deterministically by the response validator.)*
* **Formatting & style rules:**
  > *"From now on, always format your response in a numbered list if they're tasks."*
  > *"Remember to keep summaries under 5 bullet points."*
* **View or remove rules:**
  > *"Show me my standing instructions."*
  > *"Forget the numbered list instruction."*

### Scope Hierarchy & Multi-Device Sync
Instructions are strictly isolated per **Tenant** and per **User**, applied in this priority order:
1. **Tenant Rules (`TENANT`)** — Organization-wide compliance/safety policies (can be `locked` by a tenant admin so end-users cannot disable them).
2. **Personal Global Rules (`USER_GLOBAL`)** — Your personal standing rules across all Spaces and devices.
3. **Space Rules (`SPACE`)** — Rules active only inside a specific Space.

When paired in a cluster, adding, editing, or deleting an instruction on any device saves locally immediately and syncs through the **Lead Node** (`POST /api/cluster/instructions/sync` + Cluster Pulse) using Last-Write-Wins + delete tombstones so all your other devices stay up to date.

---

## 5. Recurring Tasks & Exact Date/Time Reminders

You can schedule, inspect, pause, resume, or cancel both **exact date/time reminders** and **recurring autonomous tasks** directly from the Assistant chat (or from connected channels like Teams/WhatsApp).

### Examples You Can Type
* **One-time reminders (exact date/time or relative):**
  * *"Remind me to call Dr. Smith on December 3 at 2:30 PM."*
  * *"Remind me tomorrow at 9 AM to submit my Q4 expense report."*
  * *"Remind me in 30 minutes to check the deployment."*
* **Recurring tasks:**
  * *"Every morning at 8:00 AM, check the latest AI security news and send me a summary."*
  * *"Create a weekly task every Friday at 9 AM to summarize all invoices in my expenses folder."*
  * *"Every hour, monitor my server status."*
* **Managing existing tasks & reminders:**
  * *"List my scheduled tasks and reminders."*
  * *"Pause the daily AI news task."*
  * *"Resume the weekly invoice summary."*
  * *"Cancel the dentist reminder."*

### How Reminders vs. Autonomous Tasks Work
* **Reminders (`REMINDER`):** Wait until the exact scheduled date/time (`nextRunAtMs`) and deliver a proactive alert directly to the Assistant, OS push notifications, and your originating channel (e.g., WhatsApp or Teams)—without wasting an LLM reasoning loop. One-time reminders automatically mark themselves `COMPLETED` after firing.
* **Autonomous Tasks (`AGENT_TASK`):** Run in an isolated sandbox at the scheduled interval, can use approved tools (Knowledge Vault, Web Browser, Enterprise Notify), and pause for **Human-in-the-Loop (HITL)** approval if the task involves a high-risk action.

---

## 6. The Three-Folder Document Architecture

Aegin intentionally separates your files into **three distinct folders** so authoritative reference truth, temporary task inputs, and AI-generated outputs never get mixed together—and so the AI never tries to "swim" through an entire personal drive.

### At a Glance

| Folder | Role | Default Path | AI Permissions | How Changes Are Detected |
| :--- | :--- | :--- | :--- | :--- |
| **1. Knowledge Vault** *(Reference Library — Truth)* | Curated, authoritative docs you want Aegin to consult (policies, contracts, manuals, specs, tax rules) | `Documents/Reveila` *(or custom folder in Settings)* | **Read-only** (Aegin cannot modify or delete files here) | Fast automatic delta-sync on startup, app resume, and Settings open (or tap **Re-Index**) |
| **2. Space Working Docs** *(Active Source Inputs)* | Temporary or project-specific files for a Space (this month's bank statement, receipts, draft decks, `+` chat attachments) | `Documents/Reveila-Working/<space-id>/` | **Read-only input** scoped strictly to that Space | **Live-read from disk** on every turn in that Space |
| **3. AI Memory** *(AI Generated Docs)* | Outputs and durable memory Aegin creates for you (summaries, reports, saved notes, resume/bio, exports) | `Documents/Reveila-Memory` *(or custom folder in Settings)* | **Read & Write** (Aegin saves here when asked to remember or export) | **Live-read from disk** on every tool call |

### How to Use Each Folder Day-to-Day

1. **Knowledge Vault (Reference Library):**
   * Keep this folder **curated** (your canonical truth docs, organized in subfolders like `policies/`, `contracts/`, `manuals/`).
   * Add files via **Settings → Knowledge Vault → `+ Import Files`** or directly in your OS file manager (Samsung My Files, Windows Explorer, macOS Finder).
   * Reference specific files or subfolders inline with **`@file`** / **`@folder`**, or pin working subsets to a Space via the folder pin icon.
   * *Note:* Scanned or graphic-only PDFs with no embedded text layer cannot be text-indexed; Aegin will alert you if any imported file has no extractable text.

2. **Space Working Docs (Project Workbenches):**
   * Tap **`+` → Attach Device File** inside any Space (or drop files directly into `Documents/Reveila-Working/<space-id>/` using your OS file manager).
   * Those files stay isolated to that Space for as long as you work on the project—they **never pollute your Knowledge Vault**.
   * When you finish a project, delete the working files in your OS file manager (or ask Aegin to distill the key takeaways into **AI Memory** first).

3. **AI Memory (AI Generated Docs):**
   * Ask Aegin in plain language to save outputs or remember facts:
     * *"Save this meeting summary to AI Memory under `notes/q4-kickoff.md`."*
     * *"Remember my updated resume and contact details in AI Memory."*
   * You can freely open, edit, or delete any file in `Documents/Reveila-Memory` using your OS file manager—Aegin always reads the latest files live.

### Handling Large Files & Large Folders Safely
* **Paginated Reading & Full-File Search:** When analyzing a long document (such as a multi-page bank statement), Aegin scales its read budget to the active model (larger chunks for cloud models, compact chunks for on-device models), paginates through remaining pages via `offset`, or runs full-file `grep` across every line.
* **Catalog-First Guardrail:** If a folder is too large to fit cleanly in one prompt, Aegin switches to a **Catalog Manifest** (filenames, sizes, dates, and 1-line previews) and inspects only the relevant files—or asks you to narrow the scope—rather than guessing from truncated fragments.
* **Quick Actions (`Summarize`, `Analyze`, `Action Items`, `Find Milestones`):** Always operate on your Space's pinned working docs; if none are pinned and your library has more than 3 files, Aegin prompts you to select the exact files or subfolder first.

### Example Prompts
* *"What were my top 5 expenses across all files in my `expenses/` folder?"*
* *"Compare the renewal terms in `contracts/vendor-a.pdf` and `contracts/vendor-b.pdf`."*
* *"What files were added or changed in my Reference Library this week?"*
* *"Save this breakdown to AI Memory as `finance/nov-summary.md`."*

---

## 7. Connecting Communication Channels (Teams, WhatsApp, Slack, Email)

Connect your messaging apps so you can **chat with Reveila from anywhere** and receive **reminders, task results, and alerts** right inside those apps.

### Step 1: Configure Outbound Delivery

#### Personal Edition (`app.edition=individual`) — In-App Settings UI (`Connect Apps`)
Individual users do **not** edit configuration files directly; all channel settings and credentials are managed inside the Aegin app UI:

1. Open **Settings → Connect Apps** (for plugin-driven two-way chat connectors like **Email (SMTP / IMAP)**) or **Settings → Channels & Notifications** (for proactive alert channels).
2. **Email (SMTP / IMAP) Bidirectional Chat:**
   * Enter your SMTP host (`host:port`), IMAP host (`host:port`), email address, App Password (encrypted in your local Secret Vault), Allowed Sender Email(s), and Subject Filter (default: `"Aegin Prompt:"`).
   * Click **Save** and **Test Connection** to verify both SMTP send and IMAP receive.
   * Send an email with subject `Aegin Prompt: <your topic>` to chat with Aegin from anywhere, and simply **Reply** (`Re: Aegin Response: ...`) to continue the conversation. All email chats appear cleanly in the **`Email`** Space with automatic live refresh and auto-scroll.
   * **Unified Remote Approvals (Email & Background Tasks):** If an email request or unattended background task triggers a governed tool action, HITL pause, or `Confirm Continue` notice, Aegin emails you the details and a 4-digit one-time code. Reply **`APPROVE <code>`** (or `/approve <code>`) or **`DENY <code>`** (or `/deny <code>`) within 15 minutes from your verified email address to complete or cancel remotely (requests requiring passwords/API keys remain app-only for security).
   * **Text-Only `@reference` & `/command` Shortcuts (Email, Slack, Teams, WhatsApp):**
     * Reference specific Knowledge Vault files or folders inline with **`@file`**, **`@folder`**, or **`@"File Name.pdf"`** (e.g., *"Summarize `@expenses/q4.pdf`"*).
     * Run instant slash commands without waiting for an LLM: **`/status`**, **`/tasks`**, **`/files [folder]`** (or `/vault`), **`/model [name|list]`**, **`/stop`**, **`/kill [taskId|all]`**, **`/approve <code>`**, **`/deny <code>`**, and **`/help`**.
3. **Other Proactive Channels:** Toggle **WhatsApp**, **Microsoft Teams**, **Slack**, or **Custom Webhook** enabled, enter credentials/webhooks, choose Minimum Severity (`INFO`, `WARNING`, `ACTION_REQUIRED`), and click **Test Connection**.

#### Enterprise Edition (`app.edition=enterprise`) — Admin Config & Secret Vault
In Enterprise deployments, outbound channels are centrally provisioned and locked by IT/Security Administrators (arbitrary `CUSTOM_WEBHOOK` endpoints are restricted to enterprise-approved channels):

1. Provision tokens and webhook URLs in **SecretManager** (never store raw tokens in plaintext config files):
   * `WHATSAPP_ACCESS_TOKEN`
   * `TEAMS_WEBHOOK_URL`
   * `SLACK_WEBHOOK_URL`
   * `EMAIL_GATEWAY_API_KEY`
2. Configure approved channels in `system-home/standard/configs/settings/channels.json`:
   ```json
   {
     "channels": [
       {
         "Id": "whatsapp",
         "Type": "WHATSAPP",
         "Enabled": true,
         "Endpoint": "https://graph.facebook.com/v20.0/<PHONE_NUMBER_ID>/messages",
         "Api.Key": "REF:WHATSAPP_ACCESS_TOKEN",
         "Channel": "<DEFAULT_RECIPIENT_PHONE>",
         "Min.Severity": "INFO"
       },
       {
         "Id": "teams-ops",
         "Type": "MICROSOFT_TEAMS",
         "Enabled": true,
         "Endpoint": "REF:TEAMS_WEBHOOK_URL",
         "Min.Severity": "INFO"
       },
       {
         "Id": "slack-ops",
         "Type": "SLACK",
         "Enabled": true,
         "Endpoint": "REF:SLACK_WEBHOOK_URL",
         "Channel": "#reveila-alerts",
         "Min.Severity": "INFO"
       },
       {
         "Id": "email-digest",
         "Type": "EMAIL",
         "Enabled": false,
         "Endpoint": "https://api.resend.com/emails",
         "Api.Key": "REF:EMAIL_GATEWAY_API_KEY",
         "From": "reveila-alerts@example.com",
         "To": ["ops@example.com"],
         "Min.Severity": "WARNING"
       }
     ]
   }
   ```
3. Verify delivery via **Test Connection** in the admin UI or `AutonomousAgent.testChannel("<channelId>")`.

### Step 2: Connect Inbound Webhooks (Talk to Reveila from External Apps)
Point your app's webhook/bot configuration to your Reveila Lead Node's HTTPS URL (Spring Boot Server or tunnelled/Tailscale Desktop Lead):

| App | How to Connect | Webhook URL |
| :--- | :--- | :--- |
| **Microsoft Teams** | Create a Teams **Outgoing Webhook** (or Bot Framework messaging endpoint) | `POST https://<host>/api/channels/teams/webhook` |
| **WhatsApp Cloud API** | 1. Add `channels.whatsapp.verify.token=<your-token>` to `reveila.properties`<br>2. In Meta Developer Console → WhatsApp → Configuration, enter the URL and verify token | `GET` & `POST https://<host>/api/channels/whatsapp/webhook?autoReply=true` |
| **Slack** | In Slack App → **Event Subscriptions**, enter the Request URL and subscribe to `app_mention` / `message.im` | `POST https://<host>/api/channels/slack/webhook?autoReply=true` |
| **Custom App / Bot** | POST JSON `{"text": "...", "userId": "...", "tenantId": "...", "spaceId": "..."}` | `POST https://<host>/api/channels/custom/webhook` |

> **Tip:** When you create a reminder from WhatsApp or Teams (e.g., *"Remind me at 4 PM to join the standup"*), Reveila automatically remembers the originating channel and conversation so the reminder delivers right back to that same app.

---

## 8. Privacy, Security & Governance Controls

* **Cluster Authentication:** Every cluster RPC requires the `X-Reveila-Cluster-Token` header matching `cluster.secret` (invalid requests are rejected with HTTP `403`). Never expose raw HTTP `8080` directly to the public internet—keep it on your private LAN, Tailscale/WireGuard, or behind TLS.
* **Zero-Trust Secret Vault (`SecretManager`):** API keys, passwords, and channel tokens are encrypted at rest and never exposed in plain text to LLMs.
* **Human-in-the-Loop (HITL) Approvals:** Sensitive tool calls (terminal commands, credential logins, high-risk tasks) pause and display a clear approval card where you can **Approve Once**, **Approve Always**, or **Deny**.
* **Per-Task & Global Kill Switch:** Immediately halt any running autonomous sandbox—or every active task globally—from the Tasks tab or CISO controls.
* **Governance Policy (`governance-policy.json`) & On-Policy-Match Mode:** Enforces prompt-injection defense, Data Loss Prevention (DLP) redaction (SSNs, credit cards, private keys, JWTs), and dual-model Safety Review auditing. Under **Settings → Assign AI Models → Governance Model**, choose **`Block Prompt`** (default, and mandatory in Enterprise edition) to reject flagged prompts immediately, or **`Confirm Continue`** (Individual edition) to show a polite confirmation dialog before proceeding on restricted-keyword matches.
* **Flight Recorder:** Maintains a tamper-evident audit trail of prompts, tool executions, approvals, and reminder deliveries.

---

## 9. Quick Troubleshooting

| Issue | What to Check |
| :--- | :--- |
| **Agent didn't follow a rule I mentioned earlier in chat** | Regular chat messages age out of the sliding window. Save it as a **Standing Instruction** (*"Remember to always..."*) so it is injected on every turn. |
| **Reminder didn't fire at the expected time** | Verify the device/server clock and timezone, and confirm the reminder is `ACTIVE` (not `PAUSED`) by asking *"List my reminders"*. |
| **Scan Wi-Fi finds no Desktop Lead** | Confirm both devices are on the same Wi-Fi subnet (guest Wi-Fi often blocks UDP broadcasts) and that Windows Firewall allows TCP `8080` and UDP `41920` on the **Private** network profile. |
| **Desktop Lead is asleep or turned off** | Aegin Mobile automatically detects the Lead is unreachable, runs cleanly in local/cloud fallback mode with its own local DB, and reconnects automatically when Desktop wakes up. |
| **Mobile isn't syncing instructions with Desktop** | Confirm both devices use the same `tenantId` & `userId`, `system.standalone=false`, matching `cluster.secret`, and that the Lead Node is reachable on Wi-Fi or Tailscale. |
| **WhatsApp webhook verification fails (403)** | Ensure the WhatsApp Verify Token configured in **Settings → Channels** (Personal) or `channels.whatsapp.verify.token` in `reveila.properties` (Enterprise) matches the Verify Token in the Meta App Dashboard. |
| **Outbound Teams/Slack/WhatsApp alert didn't arrive** | **Personal:** Open **Settings → Channels & Notifications**, confirm the channel is toggled **Enabled**, check Minimum Severity, and click **Test Connection**.<br>**Enterprise:** Verify `"Enabled": true` in `channels.json`, check `Min.Severity`, and confirm the referenced `REF:<KEY>` exists in `SecretManager`. |
| **Headless `llama-server` fails to load Qwen 4 or runs out of RAM** | Update `llama-server` to a recent `ggml-org/llama.cpp` release with `qwen4_moe` support and pass `--lazy-mode auto` so the 20B engram table stays on SSD instead of filling RAM/VRAM. |
