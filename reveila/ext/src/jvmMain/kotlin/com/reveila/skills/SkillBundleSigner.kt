package com.reveila.skills

import com.reveila.safety.LicenseManager
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * JVM-only ECDSA P-256 `.rskill` package signer for the Reveila Marketplace backend
 * and admin countersigning tools. Keep private keys strictly outside client applications.
 */
object SkillBundleSigner {

    fun signBundle(
        bundle: SkillPackageBundle,
        privateKeyPkcs8Base64: String
    ): SkillPackageBundle {
        val payload = SkillCryptoVerifier.canonicalPayloadBytes(bundle)
        val sha256 = SkillCryptoVerifier.computeSha256Hex(bundle)
        val privBytes = Base64.getDecoder().decode(LicenseManager.base64UrlToStandard(privateKeyPkcs8Base64))
        val privKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privBytes))

        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privKey)
        signer.update(payload)
        val sigBytes = signer.sign()
        val sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)

        return bundle.copy(
            manifest = bundle.manifest.copy(
                sha256 = sha256,
                signatureBase64 = sigB64
            )
        )
    }
}
