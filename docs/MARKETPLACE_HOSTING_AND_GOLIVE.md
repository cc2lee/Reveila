# Aegin Subscriptions, Skills Store & Marketplace — Hosting & Go-Live Guide

This guide explains the exact hosting services, environment variables, and Google Play / Stripe setup required to take Aegin's **Support Plan subscriptions** and **On-Demand Skills / Plugins Store** live in production.

---

## 1. Recommended Production Hosting Stack (Minimal Cost, High Reliability)

You do **not** need a heavy multi-service cloud footprint. Everything runs on **4 small, standard services** — totaling **\$0–\$5/month at launch** and scaling cleanly with revenue:

| Role | Recommended Service | Why | Est. Starting Cost |
| :--- | :--- | :--- | :--- |
| **1. Marketplace & Entitlement API** (`:server:ktor` `reveila-server-ktor.jar`) | **Google Cloud Run** *(recommended — native to Play RTDN Pub/Sub)* or **Fly.io / Railway** | Runs your lightweight Ktor JAR in a container with automatic HTTPS (`https://api.reveila.com`), scale-to-zero or 1 always-warm instance. | **\$0–\$5 / mo** (Cloud Run free tier covers 2M req/mo) |
| **2. Skills CDN & Object Storage** (signed `.rskill` bundles) | **Cloudflare R2** *(recommended)* or **AWS S3 + CloudFront** | S3-compatible API (supported natively by `S3V4SkillPresigner` with 5-min pre-signed URLs) and **\$0 egress fees** so skill downloads never spike your bill. | **\$0 / mo** (10 GB storage + 10M reads free) |
| **3. Persistent Database** (entitlements, accounts, tickets) | **Managed PostgreSQL** (**Neon**, **Supabase**, or Cloud SQL) or persistent volume on Fly.io | Stores device↔account links, Google Play/Stripe purchase tokens, community submissions, and support tickets. | **\$0 / mo** (Neon/Supabase free tier) |
| **4. Billing & Notifications** | **Google Play Console + Cloud Pub/Sub** (Android) + **Stripe** (Desktop/Web) + **Slack / HelpScout / Resend webhook** (Support Tickets) | Google Play Billing handles Android checkout & RTDN webhooks; Stripe handles Desktop/Web checkout; webhook routes Priority Support tickets straight to your team. | **\$0 fixed** (transaction fees only) |

> **Where are Skills hosted?**
> - **Type A Declarative Skills (`.rskill`)**: Hosted in **Cloudflare R2** (or served by your Ktor API). Downloaded via 5-minute AWS SigV4 pre-signed URLs after verifying the user's `RVL1` entitlement token. Fully compliant with Google Play policies (data/config, not executable bytecode).
> - **Type B Remote MCP Skills**: Hosted on your MCP gateway (`https://mcp.reveila.com/...`); mobile only stores the signed connector manifest.
> - **Type C Compiled / Native Android Modules** (e.g., `feature_pro_vision_ocr`): Packaged as **Google Play Dynamic Feature Modules** inside your `.aab` on **Google Play Console** and installed on-demand via `SplitInstallManager` after entitlement verification. Never host Android DEX/native `.so` binaries outside Google Play on Play Store builds.

---

## 2. Generate Your Production ECDSA P-256 Signing Keypair

Both `RVL1` entitlement tokens and `.rskill` packages use the same ECDSA P-256 (`SHA256withECDSA`) verification primitives:

1. Generate a keypair once using `LicenseSigner.generateEcdsaP256KeyPair()`.
2. Store **`REVEILA_LICENSE_PRIVATE_KEY`** **only** in your server secret manager (Cloud Run Secret Manager / Fly Secrets) — **never** commit it to Git or ship it in the app.
3. Embed **`REVEILA_LICENSE_PUBLIC_KEY`** in Aegin's `reveila.properties`:
   ```properties
   license.enforcement.enabled=true
   license.public.key=<YOUR_PUBLIC_KEY_X509_BASE64>
   skills.require.signature=true
   ```
   *(All base Aegin Mobile features remain free; `license.enforcement.enabled=true` only gates Priority Support and paid `skill:*` bundles.)*

---

## 3. Server Environment Variables (`:server:ktor`)

Configure these on Cloud Run / Fly.io / Railway:

```bash
# Core Server & Signing
SERVER_PORT=8080
REVEILA_MARKETPLACE_BASE_URL=https://api.reveila.com
REVEILA_LICENSE_PRIVATE_KEY=<ECDSA_P256_PKCS8_BASE64>
REVEILA_LICENSE_PUBLIC_KEY=<ECDSA_P256_X509_BASE64>
MARKETPLACE_DATA_DIR=/data/marketplace

# Google Play Billing & RTDN Verification (Android)
GOOGLE_PLAY_PACKAGE_NAME=com.reveila.aegin
GOOGLE_PLAY_SERVICE_ACCOUNT_JSON=<FULL_SERVICE_ACCOUNT_JSON>

# Cloudflare R2 / S3-Compatible Skills CDN
R2_ENDPOINT=https://<ACCOUNT_ID>.r2.cloudflarestorage.com
R2_BUCKET=reveila-skills
R2_ACCESS_KEY_ID=<R2_ACCESS_KEY>
R2_SECRET_ACCESS_KEY=<R2_SECRET_KEY>
R2_REGION=auto

# Stripe (Desktop & Web Checkout)
STRIPE_SECRET_KEY=sk_live_...
STRIPE_WEBHOOK_SECRET=whsec_...
STRIPE_SUCCESS_URL=https://reveila.com/aegin/checkout-success
STRIPE_CANCEL_URL=https://reveila.com/aegin/checkout-cancel

# Priority Support Ticket Routing (Slack / Discord / Zendesk / HelpScout webhook)
SUPPORT_WEBHOOK_URL=https://hooks.slack.com/services/...
```

---

## 4. Google Play Console Setup Checklist

1. **Create Products in Play Console → Monetize:**
   - **Subscriptions:**
     - `aegin_support_plus_monthly` (Monthly Support Plan)
     - `aegin_support_plus_annual` (Annual Support Plan)
     - *(Optional)* `aegin_skills_pass_monthly` (All-Access Skills Pass)
   - **In-App Products (One-Time Non-Consumable):**
     - `skill_job_hunter`
     - `skill_finance_digest`
     - `skill_cloud_mcp_connectors`
     - `skill_pro_vision_ocr`
2. **Create a Google Cloud Service Account** with **Android Publisher API** enabled, link it in **Play Console → Users and permissions** (grant *View financial data* + *Manage orders and subscriptions*), download the JSON key, and set `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`.
3. **Wire Real-Time Developer Notifications (RTDN):**
   - Create a Google Cloud Pub/Sub topic (e.g., `projects/<proj>/topics/aegin-play-rtdn`) and grant `google-play-developer-notifications@system.gserviceaccount.com` the **Pub/Sub Publisher** role.
   - Add a Push Subscription pointing to `https://api.reveila.com/v1/billing/google-play/rtdn`.
   - Paste the topic name into **Play Console → Monetization setup → Real-time developer notifications**.

---

## 5. Stripe Setup Checklist (Desktop / Web Cross-Platform)

1. Create matching recurring Prices (`aegin_support_plus_monthly`, `aegin_support_plus_annual`) and one-time Prices for each paid skill in Stripe Dashboard, and map them via `STRIPE_PRICE_<SKU>` env vars (or in the skill manifest `stripePriceId`).
2. Add a Stripe Webhook endpoint pointing to `https://api.reveila.com/v1/billing/stripe/webhook` subscribed to:
   - `checkout.session.completed`
   - `invoice.paid`
   - `customer.subscription.updated`
   - `customer.subscription.deleted`
   - `charge.refunded`
3. Copy the signing secret into `STRIPE_WEBHOOK_SECRET`.

---

## 6. Uploading `.rskill` Bundles to Cloudflare R2

Upload each signed `.rskill.json` file to R2 using the object key convention:
```
skills/<skillId>/<version>/<skillId>.rskill.json
```
When a user taps **Install** in Aegin, `GET /v1/skills/{skillId}/download` verifies their `RVL1` token and returns a 5-minute AWS SigV4 pre-signed R2 URL directly to the device.
