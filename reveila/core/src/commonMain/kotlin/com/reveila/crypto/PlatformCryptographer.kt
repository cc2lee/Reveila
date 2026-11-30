package com.reveila.crypto

/**
 * Multiplatform cryptographic operations for sovereign execution across devices.
 */
interface PlatformCryptographer {
    fun encrypt(data: ByteArray, secretKey: ByteArray): ByteArray
    fun decrypt(encryptedData: ByteArray, secretKey: ByteArray): ByteArray
    fun sha256(data: ByteArray): ByteArray
    fun base64Encode(data: ByteArray): String
    fun base64Decode(encoded: String): ByteArray

    /**
     * Verifies an ECDSA P-256 (`SHA256withECDSA`) DER signature over [data] using an X.509 DER-encoded public key.
     */
    fun verifyEcdsaP256Signature(
        data: ByteArray,
        signatureDer: ByteArray,
        publicKeyX509Der: ByteArray
    ): Boolean = false

    companion object {
        operator fun invoke(): PlatformCryptographer = createPlatformCryptographer()
    }
}

expect fun createPlatformCryptographer(): PlatformCryptographer
