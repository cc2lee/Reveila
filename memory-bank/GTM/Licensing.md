# 🔐 Reveila-Suite & Aegin — Offline-First Licensing Architecture

> **GTM Suite:** [Marketing Kit](./Marketing.md) · [GTM & Monetization Plan](./Monetization.md) · **Licensing Architecture**

For an **offline-first, sovereign** platform like Reveila-Suite & Aegin, licensing uses **asymmetric cryptographically signed license keys (`RVL1`)** verified 100% offline via an embedded public key—paired with **Google Play Billing** on Android and **Lemon Squeezy / Paddle** on Desktop and Server.

---

## 1. Cryptography Choice (Zero-Dependency KMP)

Symmetric HMAC or plain hashes are insecure in distributed apps (if the secret ships in the binary, anyone can forge keys). Reveila uses **asymmetric signing**:

* **Private Key:** Kept strictly outside client binaries (in a serverless webhook for Pro renewals or an offline CLI for Enterprise site licenses).
* **Public Key:** Embedded inside the Aegin / Reveila app. Anyone can *verify* a license offline, but nobody can *forge* one.

| Algorithm | KMP & Platform Fit | Status in Reveila |
| :--- | :--- | :--- |
| **`ECDSA P-256` (`SHA256withECDSA`)** | **Zero external dependencies** — native in JVM 17+, Android API 26+ (matching `androidMinSdk`), and Apple `Security.framework`. | **Implemented** in `PlatformCryptographer` (`jvmMain` & `androidMain`). |
| **`Ed25519`** | Compact 64-byte signatures; native in JVM 15+ and Apple CryptoKit (requires Android API 33+ or a small KMP verifier for API 26–32). | Optional future upgrade path. |

---

## 2. License Key Format (`RVL1.<payload>.<signature>`)

A compact, self-contained signed token encoded as `RVL1.<base64url(payloadJson)>.<base64url(derSignature)>`:

```json
{
  "lic": "lic_01J9XYZ",
  "tier": "PRO",
  "edition": "individual",
  "sub": "alice@example.com",
  "tenantId": "",
  "maxDevices": 5,
  "features": ["cluster_sync", "multimodal_specialists", "channels"],
  "iat": 1764280000,
  "exp": 1795816000,
  "graceSec": 604800
}
```

* **Founding Member Lifetime:** Set `"exp": 0` (perpetual, never expires).
* **Offline Grace Period:** Default `"graceSec": 604800` (7 days) so renewing subscribers are never locked out during offline travel.
* **Enterprise Binding:** Set `"tier": "ENTERPRISE"` and `"tenantId": "<org-tenant-id>"` so site licenses are cryptographically bound to the customer's tenant.

---

## 3. Validation Flow & Free-by-Default Launch Mode

### Free / Early-Access Default (`license.enforcement.enabled=false`)
Aegin ships in **Free / Early-Access** mode by default (`enforceLicenseGating = false`), allowing all personal and Pro features out of the box during initial adoption. Whenever you are ready to enable paid gating, flip `license.enforcement.enabled=true` and configure `license.public.key=<base64-x509-public-key>`.

### Offline Verification Steps (Works in Airplane Mode)
1. Load key from `${system.home}/configs/license.key` (or `reveila.license.key` property).
2. Split `RVL1.<payloadB64>.<sigB64>` and Base64URL-decode both parts.
3. Verify the DER signature over the raw payload bytes using `PlatformCryptographer.verifyEcdsaP256Signature(...)` and the embedded public key.
4. Reject immediately on invalid signature (falling back to `FREE` tier).
5. Check expiry (`exp == 0` or `now <= exp + graceSec`), `tenantId` match (for `ENTERPRISE`), and requested feature flags (`LicenseManager.hasFeature(...)`).

---

## 4. Automated Issuing & Billing Channels

* **Android (Aegin Mobile):** Use **Google Play Billing** (`BillingClient`) for Pro subscriptions—Google handles checkout, renewals, receipts, and global tax.
* **Desktop & Headless Server:** Use **Lemon Squeezy** or **Paddle** (Merchant of Record—handles global VAT/sales tax automatically):
  1. Customer purchases Pro (Monthly, Annual, or Founding Lifetime).
  2. Payment webhook (`order_created` / `subscription_payment_success`) calls a lightweight serverless function (e.g., Cloudflare Worker) holding the ECDSA private key.
  3. The function signs an `RVL1` token (with `exp` set to the billing period end) and emails it to the buyer (or returns it on weekly background refresh).
* **Enterprise Air-Gapped Site Licenses:** Mint an `RVL1` license offline with `LicenseSigner` and deliver the `license.key` file directly to the customer's IT admin—zero phone-home required.

---

## 5. Implementation Reference

| Component | Location | Responsibility |
| :--- | :--- | :--- |
| **`PlatformCryptographer`** | `reveila/core/src/*/kotlin/com/reveila/crypto/PlatformCryptographer*.kt` | Native zero-dependency `verifyEcdsaP256Signature(...)` on JVM 17+ and Android API 26+. |
| **`LicenseManager`** | `reveila/core/src/commonMain/kotlin/com/reveila/safety/LicenseManager.kt` | Offline `RVL1` verification, tier/feature gating (`FREE` / `PRO` / `ENTERPRISE`), grace periods, tenant binding, and Free-by-Default mode. |
| **`LicenseSigner`** | `reveila/core/src/jvmMain/kotlin/com/reveila/safety/LicenseSigner.kt` | JVM-only keypair generation (`generateEcdsaP256KeyPair()`) and offline license minting (`signLicense(...)`). |
| **`LicenseManagerTest`** | `reveila/core/src/jvmTest/kotlin/com/reveila/safety/LicenseManagerTest.kt` | Unit tests covering Free-by-Default mode, Pro Lifetime tokens, tamper/wrong-key rejection, grace periods, expiry, and Enterprise tenant binding. |
