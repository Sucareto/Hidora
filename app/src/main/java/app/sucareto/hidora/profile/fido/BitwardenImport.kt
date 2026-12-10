package app.sucareto.hidora.profile.fido

import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

class ImportException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { FORMAT, ENCRYPTED, EMPTY }
}

class ImportResult(val credentials: List<ResidentCredential>, val skipped: Int)

object BitwardenImport {
    private const val KEY_ALGORITHM_ECDSA = "ECDSA"
    private const val KEY_CURVE_P256 = "P-256"
    private const val BASE64_PREFIX = "b64."
    private const val GUID_BYTES = 16
    private const val KEY_FACTORY_EC = "EC"

    fun parse(json: String): ImportResult {
        val root = try {
            JSONObject(json)
        } catch (_: JSONException) {
            throw ImportException(ImportException.Reason.FORMAT)
        }
        if (root.optBoolean("encrypted") || root.optBoolean("passwordProtected")) {
            throw ImportException(ImportException.Reason.ENCRYPTED)
        }
        val items = root.optJSONArray("items") ?: throw ImportException(ImportException.Reason.FORMAT)
        val credentials = mutableListOf<ResidentCredential>()
        var skipped = 0
        for (i in 0 until items.length()) {
            val passkeys = items.optJSONObject(i)?.optJSONObject("login")?.optJSONArray("fido2Credentials") ?: continue
            for (j in 0 until passkeys.length()) {
                val credential = passkeys.optJSONObject(j)?.let { runCatching { credential(it) }.getOrNull() }
                if (credential == null) skipped++ else credentials += credential
            }
        }
        if (credentials.isEmpty() && skipped == 0) throw ImportException(ImportException.Reason.EMPTY)
        return ImportResult(credentials, skipped)
    }

    private fun credential(entry: JSONObject): ResidentCredential? {
        if (entry.text("keyAlgorithm") != KEY_ALGORITHM_ECDSA || entry.text("keyCurve") != KEY_CURVE_P256) return null
        val rpId = entry.text("rpId") ?: return null
        val id = credentialId(entry.text("credentialId") ?: return null)
        if (id.isEmpty() || id.size > FidoVault.MAX_CREDENTIAL_ID_BYTES) return null
        val userId = base64Url(entry.text("userHandle") ?: return null)
        val key = KeyFactory.getInstance(KEY_FACTORY_EC).generatePrivate(PKCS8EncodedKeySpec(base64Url(entry.text("keyValue") ?: return null)))
            as? ECPrivateKey ?: return null
        if (key.params.order != P256.params.order) return null
        return ResidentCredential(
            id = id,
            algorithm = CredentialAlgorithm.ES256,
            privateKey = P256.toFixed(key.s),
            credProtect = CredProtect.UV_OPTIONAL,
            rpId = rpId,
            rpName = truncateName(entry.text("rpName") ?: rpId),
            userId = userId,
            userName = truncateName(entry.text("userName").orEmpty()),
            displayName = truncateName(entry.text("userDisplayName").orEmpty()),
            created = entry.text("creationDate")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                ?: System.currentTimeMillis(),
            imported = true,
            hmacSecret = true
        )
    }

    private fun credentialId(value: String): ByteArray {
        if (value.startsWith(BASE64_PREFIX)) return base64Url(value.removePrefix(BASE64_PREFIX))
        val hex = value.replace("-", "")
        require(hex.length == GUID_BYTES * 2)
        return ByteArray(GUID_BYTES) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun base64Url(value: String): ByteArray =
        Base64.getUrlDecoder().decode(value.trim().replace('+', '-').replace('/', '_').trimEnd('='))

    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
