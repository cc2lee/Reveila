# 🚀 Reveila-Suite & Aegin — Solo Developer GTM & Monetization Plan

> **GTM Suite:** [Marketing Kit](./Marketing.md) · **GTM & Monetization Plan** · [Licensing Architecture](./Licensing.md)

A zero-ad-budget, solo-developer playbook for promoting **Reveila-Suite & Aegin** organically and monetizing with high gross margins (~90%+) using **BYOK (Bring Your Own Key) + Local GGUF**.

---

## 1. Strategic Positioning: Pick One Sharp Wedge First

Do not compete head-on with OpenAI or Google on broad consumer ads. Win high-intent niches that **actively distrust cloud-only AI**:

1. **Wedge #1 — Local-First Power Users & Self-Hosters (Fastest Installs & Early Cash)**
   * **Hook:** *Offline-first AI on Android + Desktop GPU pairing over Wi-Fi/Tailscale + Multi-LLM (Vision/Audio/Image-Gen) + WhatsApp/Teams reminders—with zero cloud lock-in.*
   * **Communities:** `r/LocalLLaMA`, `r/selfhosted`, `r/homelab`, `r/androidapps`, `r/Kotlin`, Hacker News (`Show HN`), Local-LLM YouTube & Discord communities.
2. **Wedge #2 — Regulated SMBs & Enterprise IT (Highest Revenue per Deal)**
   * **Motion:** Bottom-up adoption. Engineers adopt **Aegin Personal** first, then introduce **Reveila Enterprise** at work for multi-tenant isolation, locked `TENANT` safety rules, HITL approvals, DLP redaction, and Flight Recorder compliance.

---

## 2. Zero-Budget Organic Promotion Roadmap (30-60-90 Days)

### Phase 1 (Weeks 1–2): Frictionless Try-It + 3 Raw Demo Videos
- [ ] Publish 1-click downloads: signed **Aegin Desktop** installer + **Android APK** on GitHub Releases (and Google Play).
- [ ] Verify a new user can install, pick a local/BYOK model, and run their first prompt in **under 2 minutes**.
- [ ] Record **3 authentic 45–60 second screen demos** (raw screen captures outperform polished ads with technical audiences):
  1. **Airplane Mode Demo:** Phone offline summarizing a local expenses folder in Knowledge Vault while obeying a standing instruction.
  2. **Phone + Desktop GPU Pairing:** Zero-config Wi-Fi scan / Join Code → 7B–14B local model running on Desktop from Android.
  3. **Multi-LLM + WhatsApp/Teams Demo:** Attach a photo + voice memo → Vision + Audio + Image-Gen specialists collaborate → schedule an exact reminder via WhatsApp/Teams.

### Phase 2 (Weeks 3–4): Sequenced Free High-Leverage Launches
Space launches out by 3–5 days so feedback from each launch improves the next:
- [ ] **Reddit Technical Build-Log (`r/LocalLLaMA`, `r/selfhosted`, `r/Kotlin`, `r/androiddev`):**
  * Lead with the real engineering story, not a sales pitch (e.g., *"Why I dropped LangChain4j on Android and built a pure-KMP offline-first multi-LLM agent that pairs Phone + Desktop GPU"*).
- [ ] **Hacker News (`Show HN`):**
  * Link directly to the root GitHub `README.md` (which surfaces Platform Overview, User Guide, and Developer Guide at the top). Stay active in comments for 6–8 hours answering architectural questions.
- [ ] **Product Hunt:**
  * Use the tagline, highlights, and 60-second demo script from the [Marketing Kit](./Marketing.md).
- [ ] **Niche Creator Outreach (Highest ROI for $0):**
  * Send a 3-sentence personal note + 45-second video clip to **10–15 mid-sized YouTubers & newsletter authors** (10k–150k subscribers) covering Local LLMs, `llama.cpp`, Tailscale, and Self-Hosted AI.

### Phase 3 (Ongoing, 2–3 Hours/Week): Compounding Build-in-Public Loop
- [ ] Publish **1 LinkedIn post + 1 X post per week** highlighting a real shipped engineering or privacy win (reuse blocks from the [Marketing Kit](./Marketing.md)).
- [ ] Reply helpfully to Reddit, Discord, and GitHub threads asking about offline Android LLMs, local document RAG, or self-hosted WhatsApp/Teams AI—help genuinely first, mention Aegin naturally.

---

## 3. Monetization Ladder (Mapped to `app.edition` & `LicenseManager`)

Keep **BYOK + Local GGUF** so you never subsidize users' cloud token bills out of pocket. Ship in **Free / Early-Access** mode (`license.enforcement.enabled=false`) until adoption justifies enabling Pro gating (see [Licensing Architecture](./Licensing.md)).

| Tier | Suggested Pricing | What's Included | Billing / Tax |
| :--- | :--- | :--- | :--- |
| **Aegin Personal (Free)** | **$0** | Standalone Android/Desktop, on-device GGUF, Spaces, Knowledge Vault, BYOK (Gemini/OpenAI), basic standing instructions | Free (distribution & word-of-mouth engine) |
| **Aegin Pro (Power User)** | **$9/mo** or **$79/yr**<br>*(+ **$99 Founding Lifetime** capped at 100–200 seats)* | Multi-device **Desktop Lead + Mobile Cluster** sync, **Conductor + Specialists** multi-LLM orchestration, **WhatsApp / Teams / Slack** channels, unlimited recurring tasks & reminders | **Google Play Billing** (Android) + **Lemon Squeezy or Paddle** (Desktop/Web—handles global VAT/sales tax automatically) |
| **Reveila Enterprise (Self-Hosted)** | **$29–$49/user/mo** or **$5k–$15k/yr site license** | `app.edition=enterprise`: Multi-tenant PostgreSQL, locked `TENANT` safety rules, dual-model governance audit, DLP, CISO Flight Recorder compliance export, SSO/OIDC, priority support | Direct invoice / Stripe + offline `RVL1` site license |

### Two Solo-Dev Cash-Flow Accelerators
1. **Founding Member Lifetime License ($79–$99, capped at 100–200 users):**
   * Generates immediate cash during launch week, validates willingness-to-pay fast, and turns early buyers into vocal advocates.
2. **"Done-For-You Sovereign AI Setup" ($1,500–$5,000 fixed fee):**
   * Deploy Reveila Server on a client's private hardware or VPC (small law firms, medical clinics, accounting practices, agencies) with their Knowledge Vault + Teams/WhatsApp workflows. Just **2–3 setups** fund a year of runway *and* create enterprise case studies.

---

## 4. Guardrails — What to Avoid Right Now
* **No paid ads:** AI keywords on Google/Meta/LinkedIn burn cash rapidly without a tuned enterprise funnel.
* **No flat-rate cloud token subsidies:** Keep BYOK + local models so power users stay profitable.
* **No aggressive phone-home DRM:** Respect privacy-conscious users with offline-verifiable `RVL1` ECDSA P-256 keys and a 7-day renewal grace period (see [Licensing Architecture](./Licensing.md)).
