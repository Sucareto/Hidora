package app.sucareto.hidora.profile.fido

class CtapException(val status: Int) : Exception("ctap status 0x%02x".format(status))

object CtapStatus {
    const val OK = 0x00
    const val INVALID_COMMAND = 0x01
    const val INVALID_PARAMETER = 0x02
    const val INVALID_LENGTH = 0x03
    const val CBOR_UNEXPECTED_TYPE = 0x11
    const val INVALID_CBOR = 0x12
    const val MISSING_PARAMETER = 0x14
    const val CREDENTIAL_EXCLUDED = 0x19
    const val UNSUPPORTED_ALGORITHM = 0x26
    const val OPERATION_DENIED = 0x27
    const val KEY_STORE_FULL = 0x28
    const val UNSUPPORTED_OPTION = 0x2B
    const val INVALID_OPTION = 0x2C
    const val KEEPALIVE_CANCEL = 0x2D
    const val NO_CREDENTIALS = 0x2E
    const val USER_ACTION_TIMEOUT = 0x2F
    const val NOT_ALLOWED = 0x30
    const val PIN_INVALID = 0x31
    const val PIN_BLOCKED = 0x32
    const val PIN_AUTH_INVALID = 0x33
    const val PIN_AUTH_BLOCKED = 0x34
    const val PIN_NOT_SET = 0x35
    const val PUAT_REQUIRED = 0x36
    const val PIN_POLICY_VIOLATION = 0x37
    const val UV_BLOCKED = 0x3C
    const val INVALID_SUBCOMMAND = 0x3E
    const val UNAUTHORIZED_PERMISSION = 0x40
    const val OTHER = 0x7F
}

object CtapField {
    const val ID = "id"
    const val NAME = "name"
    const val DISPLAY_NAME = "displayName"
    const val TYPE = "type"
    const val PUBLIC_KEY = "public-key"
    const val MAX_NAME_BYTES = 64
}

fun credentialDescriptor(id: ByteArray): Map<String, Any> = mapOf(CtapField.ID to id, CtapField.TYPE to CtapField.PUBLIC_KEY)

fun ResidentCredential.userEntity(withDetails: Boolean): Map<String, Any> = buildMap {
    put(CtapField.ID, userId)
    if (withDetails) {
        if (userName.isNotEmpty()) put(CtapField.NAME, userName)
        if (displayName.isNotEmpty()) put(CtapField.DISPLAY_NAME, displayName)
    }
}

fun truncateName(value: String): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    if (bytes.size <= CtapField.MAX_NAME_BYTES) return value
    var end = CtapField.MAX_NAME_BYTES
    while (end > 0 && bytes[end].toInt() and UTF8_CONTINUATION_MASK == UTF8_CONTINUATION) end--
    return String(bytes, 0, end, Charsets.UTF_8)
}

private const val UTF8_CONTINUATION_MASK = 0xC0
private const val UTF8_CONTINUATION = 0x80

object CredProtect {
    const val UV_OPTIONAL = 1
    const val UV_REQUIRED = 3
}

enum class PresenceAction { REGISTER, SIGN_IN, ALREADY_REGISTERED, VERIFY, SELECT, RESET, DELETE }

class PresenceRequest(val action: PresenceAction, val rpId: String?, val userName: String?, val verifyUser: Boolean)

enum class PresenceResult { APPROVED, VERIFIED, DENIED, TIMEOUT, CANCELLED }

fun interface PresenceGate {
    suspend fun confirm(request: PresenceRequest): PresenceResult
}

enum class FidoEventType { REGISTERED, SIGNED_IN, SILENT_SIGN_IN, RESET, PIN_SET, PIN_CHANGED, CREDENTIAL_DELETED, CREDENTIAL_UPDATED }

interface UserVerification {
    val offered: Boolean
    val available: Boolean
}

fun interface FidoEventSink {
    fun record(type: FidoEventType, detail: String?)
}

suspend fun PresenceGate.require(request: PresenceRequest): PresenceResult = checkPresence(request, confirm(request))

fun checkPresence(request: PresenceRequest, result: PresenceResult): PresenceResult =
    when (result) {
        PresenceResult.APPROVED -> if (request.verifyUser) throw CtapException(CtapStatus.OPERATION_DENIED) else result
        PresenceResult.VERIFIED -> result
        PresenceResult.DENIED -> throw CtapException(CtapStatus.OPERATION_DENIED)
        PresenceResult.TIMEOUT -> throw CtapException(CtapStatus.USER_ACTION_TIMEOUT)
        PresenceResult.CANCELLED -> throw CtapException(CtapStatus.KEEPALIVE_CANCEL)
    }

internal fun Map<*, *>.raw(key: Any): Any? = when (key) {
    is Int -> this[key.toLong()]
    else -> this[key]
}

internal fun Map<*, *>.required(key: Any): Any = raw(key) ?: throw CtapException(CtapStatus.MISSING_PARAMETER)

internal fun Map<*, *>.bytes(key: Any) = required(key) as? ByteArray ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
internal fun Map<*, *>.text(key: Any) = required(key) as? String ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
internal fun Map<*, *>.long(key: Any) = required(key) as? Long ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
internal fun Map<*, *>.int(key: Any): Int =
    long(key).takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: throw CtapException(CtapStatus.INVALID_PARAMETER)
internal fun Map<*, *>.map(key: Any) = required(key) as? Map<*, *> ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
internal fun Map<*, *>.list(key: Any) = required(key) as? List<*> ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)

internal inline fun <reified T> Map<*, *>.optional(key: Any): T? =
    raw(key)?.let { it as? T ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE) }

internal fun Map<*, *>.optionalBytes(key: Any): ByteArray? = optional(key)
internal fun Map<*, *>.optionalText(key: Any): String? = optional(key)
internal fun Map<*, *>.optionalLong(key: Any): Long? = optional(key)
internal fun Map<*, *>.optionalBool(key: Any): Boolean? = optional(key)
internal fun Map<*, *>.optionalMap(key: Any): Map<*, *>? = optional(key)
internal fun Map<*, *>.optionalList(key: Any): List<*>? = optional(key)
