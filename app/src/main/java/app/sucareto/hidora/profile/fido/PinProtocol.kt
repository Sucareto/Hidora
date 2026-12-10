package app.sucareto.hidora.profile.fido

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SharedSecret(val hmacKey: ByteArray, val aesKey: ByteArray)

class PinProtocol(val version: Int) {
    private val isOne = version == ONE
    private var keyPair = newKeyPair()
    var token: ByteArray = newToken()
        private set

    fun regenerate() {
        keyPair = newKeyPair()
    }

    fun resetToken() {
        token = newToken()
    }

    fun publicKey(): Map<Int, Any> {
        val point = (keyPair.public as ECPublicKey).w
        return mapOf(
            Cose.KTY to Cose.KTY_EC2,
            Cose.ALG to Cose.ALG_ECDH_ES_HKDF_256,
            Cose.CRV to Cose.CRV_P256,
            Cose.X to P256.toFixed(point.affineX),
            Cose.Y to P256.toFixed(point.affineY)
        )
    }

    fun decapsulate(peer: Map<*, *>): SharedSecret {
        val x = peer.optionalBytes(Cose.X)
        val y = peer.optionalBytes(Cose.Y)
        if (peer.optionalLong(Cose.KTY) != Cose.KTY_EC2.toLong() || peer.optionalLong(Cose.CRV) != Cose.CRV_P256.toLong() ||
            x?.size != P256.coordinateBytes || y?.size != P256.coordinateBytes) {
            throw CtapException(CtapStatus.INVALID_PARAMETER)
        }
        val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
        if (!onCurve(point)) throw CtapException(CtapStatus.INVALID_PARAMETER)
        val peerKey = KeyFactory.getInstance(EC).generatePublic(ECPublicKeySpec(point, P256.params))
        val z = KeyAgreement.getInstance(ECDH).run {
            init(keyPair.private)
            doPhase(peerKey, true)
            generateSecret()
        }
        try {
            if (isOne) return FidoCrypto.sha256(z).let { SharedSecret(it, it) }
            return SharedSecret(hkdf(z, HKDF_INFO_HMAC), hkdf(z, HKDF_INFO_AES))
        } finally {
            z.fill(0)
        }
    }

    fun encrypt(secret: SharedSecret, plaintext: ByteArray): ByteArray {
        val iv = if (isOne) ByteArray(AES_BLOCK) else FidoCrypto.randomBytes(AES_BLOCK)
        val body = cipher(Cipher.ENCRYPT_MODE, secret.aesKey, iv).doFinal(plaintext)
        return if (isOne) body else iv + body
    }

    fun decrypt(secret: SharedSecret, ciphertext: ByteArray): ByteArray? {
        val offset = if (isOne) 0 else AES_BLOCK
        val length = ciphertext.size - offset
        if (length < 0 || length % AES_BLOCK != 0) return null
        val iv = if (isOne) ByteArray(AES_BLOCK) else ciphertext.copyOf(AES_BLOCK)
        return cipher(Cipher.DECRYPT_MODE, secret.aesKey, iv).doFinal(ciphertext, offset, length)
    }

    fun verify(secret: SharedSecret, message: ByteArray, signature: ByteArray): Boolean = verifyMac(secret.hmacKey, message, signature)

    fun verifyToken(message: ByteArray, signature: ByteArray): Boolean = verifyMac(token, message, signature)

    private fun verifyMac(key: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        val mac = FidoCrypto.hmacSha256(key, message)
        return FidoCrypto.constantEquals(if (isOne) mac.copyOf(PROTOCOL_ONE_MAC_BYTES) else mac, signature)
    }

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray): Cipher =
        Cipher.getInstance(AES_CBC).apply { init(mode, SecretKeySpec(key, AES), IvParameterSpec(iv)) }

    private fun onCurve(point: ECPoint): Boolean {
        val curve = P256.params.curve
        val p = (curve.field as ECFieldFp).p
        val x = point.affineX
        val y = point.affineY
        if (x >= p || y >= p) return false
        val right = x.pow(3).add(curve.a.multiply(x)).add(curve.b).mod(p)
        return y.pow(2).mod(p) == right
    }

    private fun hkdf(ikm: ByteArray, info: String): ByteArray {
        val prk = FidoCrypto.hmacSha256(ByteArray(HKDF_SALT_BYTES), ikm)
        return FidoCrypto.hmacSha256(prk, info.toByteArray(Charsets.US_ASCII), byteArrayOf(HKDF_FIRST_BLOCK))
    }

    companion object {
        const val ONE = 1
        const val TWO = 2
        private const val EC = "EC"
        private const val ECDH = "ECDH"
        private const val AES = "AES"
        private const val AES_CBC = "AES/CBC/NoPadding"
        private const val AES_BLOCK = 16
        private const val TOKEN_BYTES = 32
        private const val HKDF_SALT_BYTES = 32
        private const val HKDF_FIRST_BLOCK: Byte = 1
        private const val PROTOCOL_ONE_MAC_BYTES = 16
        private const val HKDF_INFO_HMAC = "CTAP2 HMAC key"
        private const val HKDF_INFO_AES = "CTAP2 AES key"

        private fun newKeyPair(): KeyPair =
            KeyPairGenerator.getInstance(EC).apply { initialize(ECGenParameterSpec(P256.name), FidoCrypto.random) }.generateKeyPair()

        private fun newToken() = FidoCrypto.randomBytes(TOKEN_BYTES)
    }
}
