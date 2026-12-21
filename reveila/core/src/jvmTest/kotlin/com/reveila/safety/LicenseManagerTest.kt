package com.reveila.safety

import com.reveila.system.platform.PlatformSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LicenseManagerTest {

    @Test
    fun freeModeAllowsAllPersonalAndProFeaturesByDefaultUntilEnforcementIsEnabled() {
        val kp = LicenseSigner.generateEcdsaP256KeyPair()
        val manager = LicenseManager(
            publicKeyBase64 = kp.publicKeyX509Base64,
            enforceLicenseGating = false
        )

        // Default free/early-access mode: no license required
        assertTrue(manager.hasFeature(LicenseManager.FEATURE_CLUSTER_SYNC))
        assertTrue(manager.hasFeature(LicenseManager.FEATURE_MULTIMODAL_SPECIALISTS))
        assertTrue(manager.hasFeature(LicenseManager.FEATURE_CHANNELS))
        assertTrue(manager.isPro())

        // Once enforcement is turned on without a key, Pro features lock while Free features remain unlocked
        manager.setEnforcementEnabled(true)
        assertTrue(manager.hasFeature("local_ai"))
        assertTrue(manager.hasFeature("knowledge_vault"))
        assertFalse(manager.hasFeature(LicenseManager.FEATURE_CLUSTER_SYNC))
        assertFalse(manager.isPro())
    }

    @Test
    fun verifiesSignedProLifetimeAndRejectsTamperedOrWrongKeyTokens() {
        val kp = LicenseSigner.generateEcdsaP256KeyPair()
        val attackerKp = LicenseSigner.generateEcdsaP256KeyPair()
        val nowSec = PlatformSystem.currentTimeMillis() / 1000L

        val proClaims = LicenseClaims(
            licenseId = "lic-founding-001",
            tier = LicenseTier.PRO,
            edition = "individual",
            subject = "alice@example.com",
            maxDevices = 5,
            features = setOf(
                LicenseManager.FEATURE_CLUSTER_SYNC,
                LicenseManager.FEATURE_MULTIMODAL_SPECIALISTS,
                LicenseManager.FEATURE_CHANNELS
            ),
            issuedAtSec = nowSec,
            expiresAtSec = 0L // Founding Member Lifetime
        )

        val validToken = LicenseSigner.signLicense(proClaims, kp.privateKeyPkcs8Base64)
        val manager = LicenseManager(
            publicKeyBase64 = kp.publicKeyX509Base64,
            enforceLicenseGating = true
        )

        val res = manager.installLicenseKey(validToken)
        assertTrue(res.valid)
        assertEquals(LicenseTier.PRO, res.tier)
        assertTrue(manager.isPro())
        assertTrue(manager.hasFeature(LicenseManager.FEATURE_CLUSTER_SYNC))
        assertTrue(manager.hasFeature(LicenseManager.FEATURE_MULTIMODAL_SPECIALISTS))
        assertFalse(manager.hasFeature(LicenseManager.FEATURE_ENTERPRISE_GOVERNANCE))

        // Tamper with payload (e.g., flip a character) -> must fail signature verification
        val parts = validToken.split('.')
        val tamperedPayload = parts[1].dropLast(1) + if (parts[1].last() == 'A') 'B' else 'A'
        val tamperedToken = "${parts[0]}.$tamperedPayload.${parts[2]}"
        val tamperedRes = manager.verifyToken(tamperedToken)
        assertFalse(tamperedRes.valid)

        // Token signed by a different private key -> must fail
        val forgedToken = LicenseSigner.signLicense(proClaims, attackerKp.privateKeyPkcs8Base64)
        assertFalse(manager.verifyToken(forgedToken).valid)
    }

    @Test
    fun honorsGracePeriodExpiryAndEnterpriseTenantBinding() {
        val kp = LicenseSigner.generateEcdsaP256KeyPair()
        var fakeNow = 1_800_000_000L
        val manager = LicenseManager(
            publicKeyBase64 = kp.publicKeyX509Base64,
            enforceLicenseGating = true,
            clockSec = { fakeNow }
        )

        val entClaims = LicenseClaims(
            licenseId = "lic-ent-acme",
            tier = LicenseTier.ENTERPRISE,
            edition = "enterprise",
            subject = "it@acme.com",
            tenantId = "tenant-acme",
            maxDevices = 500,
            issuedAtSec = fakeNow - 100,
            expiresAtSec = fakeNow + 1000,
            graceSec = 500
        )
        val token = LicenseSigner.signLicense(entClaims, kp.privateKeyPkcs8Base64)

        // Valid for matching tenant
        val okRes = manager.verifyToken(token, expectedTenantId = "tenant-acme")
        assertTrue(okRes.valid)
        assertFalse(okRes.inGracePeriod)

        // Rejected for wrong tenant
        val wrongTenantRes = manager.verifyToken(token, expectedTenantId = "tenant-other")
        assertFalse(wrongTenantRes.valid)

        // Inside 500s grace period -> still valid with inGracePeriod = true
        fakeNow = 1_800_000_000L + 1200L
        val graceRes = manager.verifyToken(token, expectedTenantId = "tenant-acme")
        assertTrue(graceRes.valid)
        assertTrue(graceRes.inGracePeriod)

        // Past expiry + grace -> expired & invalid
        fakeNow = 1_800_000_000L + 1600L
        val expiredRes = manager.verifyToken(token, expectedTenantId = "tenant-acme")
        assertFalse(expiredRes.valid)
    }

    @Test
    fun perpetualPurchasedSkillsSurviveSupportSubscriptionExpiration() {
        val kp = LicenseSigner.generateEcdsaP256KeyPair()
        var fakeNow = 1_800_000_000L
        val manager = LicenseManager(
            publicKeyBase64 = kp.publicKeyX509Base64,
            enforceLicenseGating = true,
            clockSec = { fakeNow }
        )

        val claims = LicenseClaims(
            licenseId = "lic-sub-and-skill",
            tier = LicenseTier.PRO,
            features = setOf(
                LicenseManager.FEATURE_SUPPORT_PRIORITY,
                LicenseManager.skillFeature("job_hunter")
            ),
            perpetualSkills = setOf("job_hunter"),
            issuedAtSec = fakeNow - 10,
            expiresAtSec = fakeNow + 1000,
            graceSec = 200
        )
        val token = LicenseSigner.signLicense(claims, kp.privateKeyPkcs8Base64)
        manager.installLicenseKey(token)

        assertTrue(manager.hasSupportPriority())
        assertTrue(manager.hasSkill("job_hunter"))
        assertFalse(manager.hasSkill("finance_digest"))

        // Advance past subscription expiration + grace: Support Plan expires,
        // but perpetual one-time purchased skill 'job_hunter' remains unlocked!
        fakeNow = 1_800_000_000L + 1500L
        val expiredInstall = manager.installLicenseKey(token)
        assertFalse(expiredInstall.valid)
        assertTrue(expiredInstall.signatureVerified)
        assertFalse(manager.hasSupportPriority())
        assertTrue(manager.hasSkill("job_hunter"))
        assertEquals(setOf("job_hunter"), manager.ownedSkillIds())
    }
}
