package app.sucareto.hidora.profile.fido

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.sucareto.hidora.util.AppLog
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.ProviderException
import java.util.concurrent.CopyOnWriteArraySet
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class ResidentCredential(
    val id: ByteArray,
    val algorithm: CredentialAlgorithm,
    val privateKey: ByteArray,
    val credProtect: Int,
    val rpId: String,
    val rpName: String,
    val userId: ByteArray,
    val userName: String,
    val displayName: String,
    val created: Long,
    val imported: Boolean,
    val hmacSecret: Boolean
) {
    val rpIdHash: ByteArray by lazy { FidoCrypto.rpIdHash(rpId) }

    fun source() = CredentialSource(id, algorithm, privateKey, credProtect, hmacSecret, this)

    fun withUser(name: String, display: String) =
        ResidentCredential(id, algorithm, privateKey, credProtect, rpId, rpName, userId, name, display, created, imported, hmacSecret)
}

class CredentialSource(
    val id: ByteArray,
    val algorithm: CredentialAlgorithm,
    val privateKey: ByteArray,
    val credProtect: Int,
    val hmacSecret: Boolean,
    val resident: ResidentCredential?
)

class PinState(val hash: ByteArray?, val retries: Int)

class ExportedBackup(val bytes: ByteArray, internal val generation: Long)

sealed interface VaultStatus {
    data object Loading : VaultStatus
    data object Unreadable : VaultStatus
    class Ready(val credentials: List<ResidentCredential>, val backedUp: Boolean, val pinSet: Boolean, val pinRetries: Int) : VaultStatus
}

class BackupException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { FORMAT, PASSPHRASE }
}

class FidoVault private constructor(context: Context) {
    private class Data(
        val seed: ByteArray,
        val credentials: List<ResidentCredential>,
        val backedUp: Boolean,
        val pinHash: ByteArray?,
        val pinRetries: Int
    ) {
        fun with(
            credentials: List<ResidentCredential> = this.credentials,
            backedUp: Boolean = this.backedUp,
            pinHash: ByteArray? = this.pinHash,
            pinRetries: Int = this.pinRetries
        ) = Data(seed, credentials, backedUp, pinHash, pinRetries)
    }

    private val file = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))
    private var data: Data? = null
    private var generation = 0L
    private val replacedListeners = CopyOnWriteArraySet<() -> Unit>()

    var status by mutableStateOf<VaultStatus>(VaultStatus.Loading)
        private set

    @Synchronized
    fun load(): Boolean {
        if (data != null) return true
        val firstFailure = status != VaultStatus.Unreadable
        val loaded = runCatching { readLocal() ?: fresh().also(::save) }
            .onFailure { if (firstFailure) AppLog.e(TAG, "vault unreadable", it) }
            .getOrNull()
        if (loaded == null) {
            status = VaultStatus.Unreadable
            return false
        }
        if (!firstFailure) AppLog.w(TAG, "vault readable again")
        publish(loaded)
        return true
    }

    @Synchronized
    fun wrap(rpIdHash: ByteArray, algorithm: CredentialAlgorithm, credProtect: Int, hmacSecret: Boolean, privateKey: ByteArray): ByteArray {
        val iv = FidoCrypto.randomBytes(GCM_IV_BYTES)
        val cipher = Cipher.getInstance(AES_GCM).apply {
            init(Cipher.ENCRYPT_MODE, credentialKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            updateAAD(byteArrayOf(FORMAT_WRAPPED))
            updateAAD(rpIdHash)
        }
        val protection = credProtect or if (hmacSecret) WRAPPED_HMAC_SECRET else 0
        return byteArrayOf(FORMAT_WRAPPED) + iv + cipher.doFinal(byteArrayOf(algorithm.code.toByte(), protection.toByte()) + privateKey)
    }

    @Synchronized
    fun find(rpIdHash: ByteArray, credentialId: ByteArray): CredentialSource? =
        unwrap(rpIdHash, credentialId) ?: resident(credentialId)?.takeIf { it.rpIdHash.contentEquals(rpIdHash) }?.source()

    private fun unwrap(rpIdHash: ByteArray, credentialId: ByteArray): CredentialSource? {
        if (credentialId.size >= MIN_WRAPPED_ID_BYTES && credentialId[0] == FORMAT_WRAPPED) {
            val plain = runCatching {
                Cipher.getInstance(AES_GCM).run {
                    init(Cipher.DECRYPT_MODE, credentialKey(), GCMParameterSpec(GCM_TAG_BITS, credentialId, 1, GCM_IV_BYTES))
                    updateAAD(byteArrayOf(FORMAT_WRAPPED))
                    updateAAD(rpIdHash)
                    doFinal(credentialId, 1 + GCM_IV_BYTES, credentialId.size - 1 - GCM_IV_BYTES)
                }
            }.getOrNull() ?: return null
            val algorithm = CredentialAlgorithm.fromCode(plain[0].toInt()) ?: return null
            if (plain.size != WRAPPED_HEADER_BYTES + algorithm.privateKeyBytes) return null
            val protection = plain[1].toInt() and 0xFF
            val credProtect = protection and WRAPPED_HMAC_SECRET.inv()
            if (credProtect !in CredProtect.UV_OPTIONAL..CredProtect.UV_REQUIRED) return null
            return CredentialSource(
                credentialId,
                algorithm,
                plain.copyOfRange(WRAPPED_HEADER_BYTES, plain.size),
                credProtect,
                protection and WRAPPED_HMAC_SECRET != 0,
                null
            )
        }
        return null
    }

    @Synchronized
    fun hmacSecret(credentialId: ByteArray, userVerified: Boolean): ByteArray {
        val key = FidoCrypto.hmacSha256(loaded().seed, HMAC_SECRET_LABEL.toByteArray(Charsets.US_ASCII))
        return FidoCrypto.hmacSha256(key, credentialId, byteArrayOf(if (userVerified) 1 else 0))
    }

    @Synchronized
    fun resident(credentialId: ByteArray): ResidentCredential? =
        loaded().credentials.firstOrNull { it.id.contentEquals(credentialId) }

    @Synchronized
    fun residents(rpIdHash: ByteArray): List<ResidentCredential> =
        loaded().credentials.filter { it.rpIdHash.contentEquals(rpIdHash) }.sortedByDescending { it.created }

    @Synchronized
    fun allResidents(): List<ResidentCredential> = loaded().credentials

    @Synchronized
    fun remainingResidents(): Int = (MAX_RESIDENTS - loaded().credentials.size).coerceAtLeast(0)

    fun newResidentId(): ByteArray = byteArrayOf(FORMAT_RESIDENT) + FidoCrypto.randomBytes(RESIDENT_HANDLE_BYTES)

    @Synchronized
    fun addResident(credential: ResidentCredential): Boolean {
        val current = loaded()
        val kept = current.credentials.filterNot { it.rpId == credential.rpId && it.userId.contentEquals(credential.userId) }
        if (kept.size >= MAX_RESIDENTS) return false
        commit(current.with(credentials = kept + credential, backedUp = false))
        return true
    }

    @Synchronized
    fun importResidents(imported: List<ResidentCredential>): Int {
        val current = loaded()
        var kept = current.credentials
        var added = 0
        for (credential in imported) {
            val rest = kept.filterNot {
                it.id.contentEquals(credential.id) || (it.rpId == credential.rpId && it.userId.contentEquals(credential.userId))
            }
            if (rest.size >= MAX_RESIDENTS) break
            kept = rest + credential
            added++
        }
        if (added > 0) commit(current.with(credentials = kept, backedUp = false))
        return added
    }

    @Synchronized
    fun deleteResident(credentialId: ByteArray): Boolean {
        val current = loaded()
        val kept = current.credentials.filterNot { it.id.contentEquals(credentialId) }
        if (kept.size == current.credentials.size) return false
        commit(current.with(credentials = kept, backedUp = false))
        return true
    }

    @Synchronized
    fun updateUser(credentialId: ByteArray, name: String, displayName: String) {
        val current = loaded()
        commit(current.with(
            credentials = current.credentials.map { if (it.id.contentEquals(credentialId)) it.withUser(name, displayName) else it },
            backedUp = false
        ))
    }

    @Synchronized
    fun backedUp(): Boolean = loaded().backedUp

    @Synchronized
    fun pin(): PinState = loaded().let { PinState(it.pinHash, it.pinRetries) }

    @Synchronized
    fun setPin(hash: ByteArray, retries: Int) = commit(loaded().with(backedUp = false, pinHash = hash, pinRetries = retries))

    @Synchronized
    fun setPinRetries(retries: Int) {
        val current = loaded()
        if (current.pinRetries != retries) commit(current.with(pinRetries = retries))
    }

    @Synchronized
    fun reset() {
        commit(fresh())
        notifyReplaced()
    }

    fun addReplacedListener(listener: () -> Unit) {
        replacedListeners += listener
    }

    fun removeReplacedListener(listener: () -> Unit) {
        replacedListeners -= listener
    }

    fun exportBackup(passphrase: CharArray): ExportedBackup {
        val (current, snapshot) = synchronized(this) { loaded() to generation }
        val salt = FidoCrypto.randomBytes(SALT_BYTES)
        val iv = FidoCrypto.randomBytes(GCM_IV_BYTES)
        val header = ByteBuffer.allocate(BACKUP_HEADER_BYTES).put(BACKUP_MAGIC).putInt(PBKDF2_ITERATIONS).put(salt).put(iv).array()
        val cipher = Cipher.getInstance(AES_GCM).apply {
            init(Cipher.ENCRYPT_MODE, passphraseKey(passphrase, salt, PBKDF2_ITERATIONS), GCMParameterSpec(GCM_TAG_BITS, iv))
            updateAAD(header)
        }
        val plain = encode(current)
        try {
            return ExportedBackup(header + cipher.doFinal(plain), snapshot)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun markBackedUp(backup: ExportedBackup) {
        if (backup.generation == generation) commit(loaded().with(backedUp = true))
    }

    fun importBackup(backup: ByteArray, passphrase: CharArray) {
        if (backup.size <= BACKUP_HEADER_BYTES + GCM_TAG_BITS / 8) throw BackupException(BackupException.Reason.FORMAT)
        val buffer = ByteBuffer.wrap(backup)
        val magic = ByteArray(BACKUP_MAGIC.size).also { buffer.get(it) }
        val iterations = buffer.int
        if (!magic.contentEquals(BACKUP_MAGIC) || iterations !in 1..MAX_PBKDF2_ITERATIONS) {
            throw BackupException(BackupException.Reason.FORMAT)
        }
        val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { buffer.get(it) }
        val plain = try {
            Cipher.getInstance(AES_GCM).run {
                init(Cipher.DECRYPT_MODE, passphraseKey(passphrase, salt, iterations), GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(backup, 0, BACKUP_HEADER_BYTES)
                doFinal(backup, BACKUP_HEADER_BYTES, backup.size - BACKUP_HEADER_BYTES)
            }
        } catch (_: AEADBadTagException) {
            throw BackupException(BackupException.Reason.PASSPHRASE)
        }
        val restored = try {
            decode(plain)
        } catch (_: Exception) {
            throw BackupException(BackupException.Reason.FORMAT)
        } finally {
            plain.fill(0)
        }
        synchronized(this) { commit(restored.with(backedUp = true)) }
        notifyReplaced()
    }

    private fun fresh() = Data(FidoCrypto.randomBytes(SEED_BYTES), emptyList(), false, null, ClientPin.MAX_PIN_RETRIES)

    private fun loaded(): Data = data ?: if (load()) data!! else error("vault unreadable")

    private fun notifyReplaced() = replacedListeners.forEach { it() }

    private fun commit(next: Data) {
        save(next)
        generation++
        publish(next)
    }

    private fun publish(next: Data) {
        data = next
        status = VaultStatus.Ready(
            next.credentials.sortedWith(compareBy({ it.rpId }, { it.userName })),
            next.backedUp,
            next.pinHash != null,
            next.pinRetries
        )
    }

    private fun credentialKey(): SecretKeySpec =
        SecretKeySpec(FidoCrypto.hmacSha256(loaded().seed, CREDENTIAL_KEY_LABEL.toByteArray(Charsets.US_ASCII)), "AES")

    private fun passphraseKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, AES_KEY_BITS)
        try {
            val encoded = SecretKeyFactory.getInstance(PBKDF2).generateSecret(spec).encoded
            return SecretKeySpec(encoded, "AES").also { encoded.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    private fun readLocal(): Data? {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        require(bytes.size > LOCAL_MAGIC.size + GCM_IV_BYTES && bytes.copyOf(LOCAL_MAGIC.size).contentEquals(LOCAL_MAGIC)) { "bad vault header" }
        val key = keystoreKey(create = false) ?: error("vault key missing")
        val plain = Cipher.getInstance(AES_GCM).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, bytes, LOCAL_MAGIC.size, GCM_IV_BYTES))
            updateAAD(LOCAL_MAGIC)
            val offset = LOCAL_MAGIC.size + GCM_IV_BYTES
            doFinal(bytes, offset, bytes.size - offset)
        }
        return try {
            decode(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun save(next: Data) {
        val cipher = Cipher.getInstance(AES_GCM).apply {
            init(Cipher.ENCRYPT_MODE, keystoreKey(create = true))
            updateAAD(LOCAL_MAGIC)
        }
        val plain = encode(next)
        val body = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        check(cipher.iv.size == GCM_IV_BYTES) { "unexpected iv size" }
        val out = file.startWrite()
        try {
            out.write(LOCAL_MAGIC + cipher.iv + body)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun keystoreKey(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return try {
            generateKeystoreKey(strongBox = true)
        } catch (_: ProviderException) {
            generateKeystoreKey(strongBox = false)
        }
    }

    private fun generateKeystoreKey(strongBox: Boolean): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(AES_KEY_BITS)
                    .setIsStrongBoxBacked(strongBox)
                    .build()
            )
            generateKey()
        }

    private fun encode(value: Data): ByteArray = Cbor.encode(mapOfNotNull(
        KEY_VERSION to FORMAT_VERSION,
        KEY_SEED to value.seed,
        KEY_CREDENTIALS to value.credentials.map { c ->
            mapOf(
                CRED_ID to c.id,
                CRED_ALGORITHM to c.algorithm.code,
                CRED_PROTECT to c.credProtect,
                CRED_PRIVATE_KEY to c.privateKey,
                CRED_RP_ID to c.rpId,
                CRED_RP_NAME to c.rpName,
                CRED_USER_ID to c.userId,
                CRED_USER_NAME to c.userName,
                CRED_DISPLAY_NAME to c.displayName,
                CRED_CREATED to c.created,
                CRED_IMPORTED to c.imported,
                CRED_HMAC_SECRET to c.hmacSecret
            )
        },
        KEY_BACKED_UP to value.backedUp,
        KEY_PIN_HASH to value.pinHash,
        KEY_PIN_RETRIES to value.pinRetries
    ))

    private fun decode(bytes: ByteArray): Data {
        val map = Cbor.decode(bytes) as Map<*, *>
        require(map[KEY_VERSION.toLong()] == FORMAT_VERSION.toLong()) { "unsupported vault version" }
        val seed = map[KEY_SEED.toLong()] as ByteArray
        require(seed.size == SEED_BYTES) { "bad seed" }
        val credentials = (map[KEY_CREDENTIALS.toLong()] as List<*>).map { item ->
            val c = item as Map<*, *>
            ResidentCredential(
                id = c[CRED_ID.toLong()] as ByteArray,
                algorithm = requireNotNull(CredentialAlgorithm.fromCode((c[CRED_ALGORITHM.toLong()] as Long).toInt())) { "bad algorithm" },
                credProtect = (c[CRED_PROTECT.toLong()] as Long).toInt(),
                privateKey = c[CRED_PRIVATE_KEY.toLong()] as ByteArray,
                rpId = c[CRED_RP_ID.toLong()] as String,
                rpName = c[CRED_RP_NAME.toLong()] as String,
                userId = c[CRED_USER_ID.toLong()] as ByteArray,
                userName = c[CRED_USER_NAME.toLong()] as String,
                displayName = c[CRED_DISPLAY_NAME.toLong()] as String,
                created = c[CRED_CREATED.toLong()] as Long,
                imported = c[CRED_IMPORTED.toLong()] as Boolean,
                hmacSecret = c[CRED_HMAC_SECRET.toLong()] as Boolean
            ).also {
                require(it.id.size in 1..MAX_CREDENTIAL_ID_BYTES) { "bad credential id" }
                require(it.privateKey.size == it.algorithm.privateKeyBytes) { "bad private key" }
                require(it.credProtect in CredProtect.UV_OPTIONAL..CredProtect.UV_REQUIRED) { "bad credProtect" }
            }
        }
        require(credentials.size <= MAX_RESIDENTS) { "too many credentials" }
        val pinHash = map[KEY_PIN_HASH.toLong()] as ByteArray?
        require(pinHash == null || pinHash.size == ClientPin.PIN_HASH_BYTES) { "bad pin hash" }
        val pinRetries = (map[KEY_PIN_RETRIES.toLong()] as Long).toInt()
        require(pinRetries in 0..ClientPin.MAX_PIN_RETRIES) { "bad pin retries" }
        return Data(seed, credentials, map[KEY_BACKED_UP.toLong()] as Boolean, pinHash, pinRetries)
    }

    companion object {
        private const val TAG = "FidoVault"
        private const val FILE_NAME = "fido_vault.bin"
        private const val KEY_ALIAS = "fido_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val PBKDF2 = "PBKDF2WithHmacSHA256"
        private const val CREDENTIAL_KEY_LABEL = "hidora fido credential key v1"
        private const val HMAC_SECRET_LABEL = "hidora fido hmac-secret v1"
        const val MAX_RESIDENTS = 200
        private const val AES_KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val GCM_IV_BYTES = 12
        private const val SEED_BYTES = 32
        private const val SALT_BYTES = 16
        private const val RESIDENT_HANDLE_BYTES = 32
        private const val FORMAT_RESIDENT: Byte = 0x02
        private const val FORMAT_WRAPPED: Byte = 0x03
        private const val WRAPPED_HEADER_BYTES = 2
        private const val WRAPPED_HMAC_SECRET = 0x80
        private const val MIN_WRAPPED_ID_BYTES = 1 + GCM_IV_BYTES + WRAPPED_HEADER_BYTES + GCM_TAG_BITS / 8
        const val MAX_CREDENTIAL_ID_BYTES = 128
        private const val PBKDF2_ITERATIONS = 600_000
        private const val MAX_PBKDF2_ITERATIONS = 2_000_000
        private val LOCAL_MAGIC = "HFV1".toByteArray(Charsets.US_ASCII)
        private val BACKUP_MAGIC = "HFB1".toByteArray(Charsets.US_ASCII)
        private val BACKUP_HEADER_BYTES = BACKUP_MAGIC.size + Int.SIZE_BYTES + SALT_BYTES + GCM_IV_BYTES
        private const val FORMAT_VERSION = 1
        private const val KEY_VERSION = 1
        private const val KEY_SEED = 2
        private const val KEY_CREDENTIALS = 3
        private const val KEY_BACKED_UP = 4
        private const val KEY_PIN_HASH = 5
        private const val KEY_PIN_RETRIES = 6
        private const val CRED_ID = 1
        private const val CRED_PRIVATE_KEY = 2
        private const val CRED_RP_ID = 3
        private const val CRED_RP_NAME = 4
        private const val CRED_USER_ID = 5
        private const val CRED_USER_NAME = 6
        private const val CRED_DISPLAY_NAME = 7
        private const val CRED_CREATED = 8
        private const val CRED_ALGORITHM = 9
        private const val CRED_PROTECT = 10
        private const val CRED_IMPORTED = 11
        private const val CRED_HMAC_SECRET = 12

        @Volatile private var instance: FidoVault? = null

        private fun mapOfNotNull(vararg pairs: Pair<Int, Any?>): Map<Int, Any> =
            pairs.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

        fun get(context: Context): FidoVault =
            instance ?: synchronized(this) { instance ?: FidoVault(context.applicationContext).also { instance = it } }
    }
}
