package com.reveila.safety

import com.reveila.util.json.JsonUtil
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * JVM-only offline license minting utility for generating ECDSA P-256 keypairs and signing
 * `RVL1.<payload>.<signature>` license tokens (for Lemon Squeezy/Paddle webhooks or air-gapped Enterprise CLI).
 *
 * Keep private keys strictly outside client applications!
 */
object LicenseSigner {

    data class GeneratedKeyPair(
        val publicKeyX509Base64: String,
        val privateKeyPkcs8Base64: String
    )

    fun generateEcdsaP256KeyPair(): GeneratedKeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        val privB64 = Base64.getEncoder().encodeToString(kp.private.encoded)
        return GeneratedKeyPair(pubB64, privB64)
    }

    fun signLicense(claims: LicenseClaims, privateKeyPkcs8Base64: String): String {
        val payloadJson = JsonUtil.toJsonString(claims.toMap())
        val payloadBytes = payloadJson.encodeToByteArray()

        val privBytes = Base64.getDecoder().decode(LicenseManager.base64UrlToStandard(privateKeyPkcs8Base64))
        val privKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privBytes))

        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privKey)
        signer.update(payloadBytes)
        val sigBytes = signer.sign()

        val urlEnc = Base64.getUrlEncoder().withoutPadding()
        val payloadPart = urlEnc.encodeToString(payloadBytes)
        val sigPart = urlEnc.encodeToString(sigBytes)
        return "${LicenseManager.TOKEN_PREFIX}.$payloadPart.$sigPart"
    }
}
