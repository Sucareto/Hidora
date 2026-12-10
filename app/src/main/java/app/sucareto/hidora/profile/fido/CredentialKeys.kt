package app.sucareto.hidora.profile.fido

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.x9.X9ECParameters
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.signers.MLDSASigner
import org.bouncycastle.math.ec.FixedPointCombMultiplier

object Cose {
    const val KTY = 1
    const val ALG = 3
    const val CRV = -1
    const val X = -2
    const val Y = -3
    const val AKP_PUB = -1
    const val KTY_OKP = 1
    const val KTY_EC2 = 2
    const val KTY_AKP = 7
    const val CRV_P256 = 1
    const val CRV_P384 = 2
    const val CRV_ED25519 = 6
    const val ALG_ES256 = -7
    const val ALG_ESP256 = -9
    const val ALG_ES384 = -35
    const val ALG_ESP384 = -51
    const val ALG_EDDSA = -8
    const val ALG_ED25519 = -19
    const val ALG_ML_DSA_44 = -48
    const val ALG_ML_DSA_65 = -49
    const val ALG_ML_DSA_87 = -50
    const val ALG_ECDH_ES_HKDF_256 = -25
}

enum class CredentialAlgorithm(val coseId: Int, val code: Int, val label: String, private val keys: KeyType) {
    ES256(Cose.ALG_ES256, 1, "P-256", EcdsaKeys.P256_SHA256),
    ESP256(Cose.ALG_ESP256, 2, "P-256", EcdsaKeys.P256_SHA256),
    ES384(Cose.ALG_ES384, 3, "P-384", EcdsaKeys.P384_SHA384),
    ESP384(Cose.ALG_ESP384, 4, "P-384", EcdsaKeys.P384_SHA384),
    EDDSA(Cose.ALG_EDDSA, 5, "Ed25519", Ed25519Keys),
    ED25519(Cose.ALG_ED25519, 6, "Ed25519", Ed25519Keys),
    ML_DSA_44(Cose.ALG_ML_DSA_44, 7, "ML-DSA-44", MlDsaKeys.ML_DSA_44),
    ML_DSA_65(Cose.ALG_ML_DSA_65, 8, "ML-DSA-65", MlDsaKeys.ML_DSA_65),
    ML_DSA_87(Cose.ALG_ML_DSA_87, 9, "ML-DSA-87", MlDsaKeys.ML_DSA_87);

    val privateKeyBytes: Int get() = keys.privateKeyBytes

    fun generate(): ByteArray = keys.generate()

    fun sign(privateKey: ByteArray, message: ByteArray): ByteArray = keys.sign(privateKey, message)

    fun publicKeyMap(privateKey: ByteArray): Map<Int, Any> = keys.publicKey(privateKey, coseId)

    fun publicKey(privateKey: ByteArray): ByteArray = Cbor.encode(publicKeyMap(privateKey))

    companion object {
        fun fromCose(id: Long): CredentialAlgorithm? = entries.firstOrNull { it.coseId.toLong() == id }

        fun fromCode(code: Int): CredentialAlgorithm? = entries.firstOrNull { it.code == code }
    }
}

sealed interface KeyType {
    val privateKeyBytes: Int

    fun generate(): ByteArray

    fun sign(privateKey: ByteArray, message: ByteArray): ByteArray

    fun publicKey(privateKey: ByteArray, coseId: Int): Map<Int, Any>
}

class EcdsaKeys private constructor(private val curve: EcCurve, private val signature: String, private val coseCurve: Int) : KeyType {
    override val privateKeyBytes get() = curve.coordinateBytes

    override fun generate(): ByteArray {
        val pair = KeyPairGenerator.getInstance(EC).apply { initialize(ECGenParameterSpec(curve.name), FidoCrypto.random) }
            .generateKeyPair()
        return curve.toFixed((pair.private as ECPrivateKey).s)
    }

    override fun sign(privateKey: ByteArray, message: ByteArray): ByteArray {
        val key = KeyFactory.getInstance(EC).generatePrivate(ECPrivateKeySpec(BigInteger(1, privateKey), curve.params))
        return Signature.getInstance(signature).run {
            initSign(key)
            update(message)
            sign()
        }
    }

    override fun publicKey(privateKey: ByteArray, coseId: Int): Map<Int, Any> {
        val point = FixedPointCombMultiplier().multiply(curve.curve.g, BigInteger(1, privateKey)).normalize()
        return mapOf(
            Cose.KTY to Cose.KTY_EC2,
            Cose.ALG to coseId,
            Cose.CRV to coseCurve,
            Cose.X to point.affineXCoord.encoded,
            Cose.Y to point.affineYCoord.encoded
        )
    }

    companion object {
        private const val EC = "EC"
        val P256_SHA256 = EcdsaKeys(P256, "SHA256withECDSA", Cose.CRV_P256)
        val P384_SHA384 = EcdsaKeys(P384, "SHA384withECDSA", Cose.CRV_P384)
    }
}

data object Ed25519Keys : KeyType {
    override val privateKeyBytes = Ed25519PrivateKeyParameters.KEY_SIZE

    override fun generate(): ByteArray = Ed25519PrivateKeyParameters(FidoCrypto.random).encoded

    override fun sign(privateKey: ByteArray, message: ByteArray): ByteArray =
        Ed25519Signer().run {
            init(true, Ed25519PrivateKeyParameters(privateKey, 0))
            update(message, 0, message.size)
            generateSignature()
        }

    override fun publicKey(privateKey: ByteArray, coseId: Int): Map<Int, Any> = mapOf(
        Cose.KTY to Cose.KTY_OKP,
        Cose.ALG to coseId,
        Cose.CRV to Cose.CRV_ED25519,
        Cose.X to Ed25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded
    )
}

class MlDsaKeys private constructor(private val parameters: MLDSAParameters) : KeyType {
    override val privateKeyBytes = SEED_BYTES

    override fun generate(): ByteArray = FidoCrypto.randomBytes(SEED_BYTES)

    override fun sign(privateKey: ByteArray, message: ByteArray): ByteArray =
        MLDSASigner().run {
            init(true, ParametersWithRandom(MLDSAPrivateKeyParameters(parameters, privateKey), FidoCrypto.random))
            update(message, 0, message.size)
            generateSignature()
        }

    override fun publicKey(privateKey: ByteArray, coseId: Int): Map<Int, Any> = mapOf(
        Cose.KTY to Cose.KTY_AKP,
        Cose.ALG to coseId,
        Cose.AKP_PUB to MLDSAPrivateKeyParameters(parameters, privateKey).publicKey
    )

    companion object {
        private const val SEED_BYTES = 32
        val ML_DSA_44 = MlDsaKeys(MLDSAParameters.ml_dsa_44)
        val ML_DSA_65 = MlDsaKeys(MLDSAParameters.ml_dsa_65)
        val ML_DSA_87 = MlDsaKeys(MLDSAParameters.ml_dsa_87)
    }
}

class EcCurve(val name: String, val coordinateBytes: Int) {
    val params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec(name)) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    val curve: X9ECParameters by lazy { CustomNamedCurves.getByName(name) }

    fun toFixed(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == coordinateBytes -> raw
            raw.size > coordinateBytes -> raw.copyOfRange(raw.size - coordinateBytes, raw.size)
            else -> ByteArray(coordinateBytes - raw.size) + raw
        }
    }
}

val P256 = EcCurve("secp256r1", 32)

val P384 = EcCurve("secp384r1", 48)

object FidoCrypto {
    private const val HMAC_SHA256 = "HmacSHA256"

    val random = SecureRandom()

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun rpIdHash(rpId: String): ByteArray = sha256(rpId.toByteArray(Charsets.UTF_8))

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance(HMAC_SHA256).run {
        init(SecretKeySpec(key, HMAC_SHA256))
        parts.forEach(::update)
        doFinal()
    }

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun constantEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}
