package app.sucareto.hidora.profile.fido

import android.os.SystemClock

class ClientPin(
    private val vault: FidoVault,
    private val gate: PresenceGate,
    private val uvConfigured: () -> Boolean,
    private val events: FidoEventSink
) {
    private class TokenState {
        var protocol = 0
        var permissions = 0
        var rpId: String? = null
        var issuedAt = 0L
        var used = false
        var userPresent = false
        var userVerified = false
        var inUse = false
    }

    val protocols = listOf(PinProtocol(PinProtocol.TWO), PinProtocol(PinProtocol.ONE))
    private val token = TokenState()
    private var consecutiveMismatches = 0

    val pinSet: Boolean get() = vault.pin().hash != null
    val pinBlocked: Boolean get() = vault.pin().let { it.hash != null && it.retries <= 0 }
    val uvEnabled: Boolean get() = uvConfigured() && !pinBlocked
    val isProtected: Boolean get() = pinSet || uvEnabled

    fun powerUp() {
        protocols.forEach {
            it.regenerate()
            it.resetToken()
        }
        stopToken()
        consecutiveMismatches = 0
    }

    fun protocol(version: Long?): PinProtocol {
        if (version == null) throw CtapException(CtapStatus.MISSING_PARAMETER)
        return protocols.firstOrNull { it.version.toLong() == version } ?: throw CtapException(CtapStatus.INVALID_PARAMETER)
    }

    fun verifyToken(protocol: PinProtocol, message: ByteArray, param: ByteArray): Boolean {
        if (!tokenInUse() || token.protocol != protocol.version) return false
        if (!protocol.verifyToken(message, param)) return false
        token.used = true
        return true
    }

    fun tokenHasPermission(permission: Int): Boolean = tokenInUse() && token.permissions and permission != 0

    val tokenRpId: String? get() = token.rpId

    fun bindTokenRpId(rpId: String) {
        if (token.rpId == null) token.rpId = rpId
    }

    fun tokenUserPresent(): Boolean =
        tokenInUse() && token.userPresent && SystemClock.elapsedRealtime() - token.issuedAt <= USER_PRESENT_LIMIT_MS

    fun tokenUserVerified(): Boolean = tokenInUse() && token.userVerified

    fun consumeTokenFlags() {
        if (!tokenInUse()) return
        token.userPresent = false
        token.userVerified = false
        token.permissions = 0
    }

    suspend fun handle(params: Map<*, *>): Map<Int, Any> = when (params.int(PARAM_SUB_COMMAND)) {
        SUB_GET_PIN_RETRIES -> mapOf(RESP_PIN_RETRIES to vault.pin().retries, RESP_POWER_CYCLE_STATE to authBlocked())
        SUB_GET_KEY_AGREEMENT -> mapOf(RESP_KEY_AGREEMENT to protocol(params.optionalLong(PARAM_PROTOCOL)).apply { regenerate() }.publicKey())
        SUB_SET_PIN -> setPin(params)
        SUB_CHANGE_PIN -> changePin(params)
        SUB_GET_PIN_TOKEN -> pinToken(params, withPermissions = false)
        SUB_GET_TOKEN_USING_UV -> uvToken(params)
        SUB_GET_UV_RETRIES -> mapOf(RESP_UV_RETRIES to MAX_UV_RETRIES)
        SUB_GET_TOKEN_USING_PIN -> pinToken(params, withPermissions = true)
        else -> throw CtapException(CtapStatus.INVALID_SUBCOMMAND)
    }

    private fun setPin(params: Map<*, *>): Map<Int, Any> {
        val protocol = protocol(params.optionalLong(PARAM_PROTOCOL))
        val peer = params.map(PARAM_KEY_AGREEMENT)
        val newPinEnc = params.bytes(PARAM_NEW_PIN_ENC)
        val auth = params.bytes(PARAM_PIN_UV_AUTH_PARAM)
        if (pinSet) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        val shared = protocol.decapsulate(peer)
        if (!protocol.verify(shared, newPinEnc, auth)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        val newPin = decryptNewPin(protocol, shared, newPinEnc)
        try {
            vault.setPin(pinHash(newPin), MAX_PIN_RETRIES)
        } finally {
            newPin.fill(0)
        }
        events.record(FidoEventType.PIN_SET, null)
        return emptyMap()
    }

    private fun changePin(params: Map<*, *>): Map<Int, Any> {
        val protocol = protocol(params.optionalLong(PARAM_PROTOCOL))
        val peer = params.map(PARAM_KEY_AGREEMENT)
        val pinHashEnc = params.bytes(PARAM_PIN_HASH_ENC)
        val newPinEnc = params.bytes(PARAM_NEW_PIN_ENC)
        val auth = params.bytes(PARAM_PIN_UV_AUTH_PARAM)
        checkPinUsable()
        val shared = protocol.decapsulate(peer)
        if (!protocol.verify(shared, newPinEnc + pinHashEnc, auth)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        checkPinHash(protocol, shared, pinHashEnc)
        val newPin = decryptNewPin(protocol, shared, newPinEnc)
        try {
            vault.setPin(pinHash(newPin), MAX_PIN_RETRIES)
        } finally {
            newPin.fill(0)
        }
        protocols.forEach { it.resetToken() }
        stopToken()
        events.record(FidoEventType.PIN_CHANGED, null)
        return emptyMap()
    }

    private fun pinToken(params: Map<*, *>, withPermissions: Boolean): Map<Int, Any> {
        val protocol = protocol(params.optionalLong(PARAM_PROTOCOL))
        val peer = params.map(PARAM_KEY_AGREEMENT)
        val pinHashEnc = params.bytes(PARAM_PIN_HASH_ENC)
        val permissions: Int
        val rpId: String?
        if (withPermissions) {
            permissions = permissions(params)
            rpId = params.optionalText(PARAM_RP_ID)
            checkPermissions(permissions, rpId)
        } else {
            if (params.raw(PARAM_PERMISSIONS) != null || params.raw(PARAM_RP_ID) != null) {
                throw CtapException(CtapStatus.INVALID_PARAMETER)
            }
            permissions = PERMISSION_MC or PERMISSION_GA
            rpId = null
        }
        checkPinUsable()
        val shared = protocol.decapsulate(peer)
        checkPinHash(protocol, shared, pinHashEnc)
        issueToken(protocol, permissions, rpId, userPresent = false)
        return mapOf(RESP_TOKEN to protocol.encrypt(shared, protocol.token))
    }

    private suspend fun uvToken(params: Map<*, *>): Map<Int, Any> {
        val protocol = protocol(params.optionalLong(PARAM_PROTOCOL))
        val peer = params.map(PARAM_KEY_AGREEMENT)
        val permissions = permissions(params)
        val rpId = params.optionalText(PARAM_RP_ID)
        checkPermissions(permissions, rpId)
        if (!uvConfigured()) throw CtapException(CtapStatus.NOT_ALLOWED)
        if (pinBlocked) throw CtapException(CtapStatus.UV_BLOCKED)
        val shared = protocol.decapsulate(peer)
        gate.require(PresenceRequest(PresenceAction.VERIFY, rpId, null, verifyUser = true))
        issueToken(protocol, permissions, rpId, userPresent = true)
        return mapOf(RESP_TOKEN to protocol.encrypt(shared, protocol.token))
    }

    private fun permissions(params: Map<*, *>): Int {
        val requested = params.long(PARAM_PERMISSIONS)
        if (requested == 0L) throw CtapException(CtapStatus.INVALID_PARAMETER)
        if (requested and SUPPORTED_PERMISSIONS.toLong().inv() != 0L) throw CtapException(CtapStatus.UNAUTHORIZED_PERMISSION)
        return requested.toInt()
    }

    private fun checkPermissions(permissions: Int, rpId: String?) {
        if (permissions and (PERMISSION_MC or PERMISSION_GA) != 0 && rpId == null) throw CtapException(CtapStatus.MISSING_PARAMETER)
    }

    private fun checkPinUsable() {
        val state = vault.pin()
        if (state.hash == null) throw CtapException(CtapStatus.PIN_NOT_SET)
        if (state.retries <= 0) throw CtapException(CtapStatus.PIN_BLOCKED)
        if (authBlocked()) throw CtapException(CtapStatus.PIN_AUTH_BLOCKED)
    }

    private fun checkPinHash(protocol: PinProtocol, shared: SharedSecret, pinHashEnc: ByteArray) {
        val state = vault.pin()
        val stored = state.hash ?: throw CtapException(CtapStatus.PIN_NOT_SET)
        val left = state.retries - 1
        vault.setPinRetries(left)
        val plain = protocol.decrypt(shared, pinHashEnc)
        val matches = plain != null && plain.size == PIN_HASH_BYTES && FidoCrypto.constantEquals(plain, stored)
        plain?.fill(0)
        if (!matches) {
            protocol.regenerate()
            consecutiveMismatches++
            throw CtapException(when {
                left <= 0 -> CtapStatus.PIN_BLOCKED
                authBlocked() -> CtapStatus.PIN_AUTH_BLOCKED
                else -> CtapStatus.PIN_INVALID
            })
        }
        vault.setPinRetries(MAX_PIN_RETRIES)
        consecutiveMismatches = 0
    }

    private fun decryptNewPin(protocol: PinProtocol, shared: SharedSecret, newPinEnc: ByteArray): ByteArray {
        val padded = protocol.decrypt(shared, newPinEnc) ?: throw CtapException(CtapStatus.INVALID_PARAMETER)
        try {
            if (padded.size != PADDED_PIN_BYTES) throw CtapException(CtapStatus.INVALID_PARAMETER)
            val length = padded.indexOfLast { it != 0.toByte() } + 1
            val codePoints = String(padded, 0, length, Charsets.UTF_8).let { it.codePointCount(0, it.length) }
            if (codePoints < MIN_PIN_LENGTH || length > MAX_PIN_BYTES) throw CtapException(CtapStatus.PIN_POLICY_VIOLATION)
            return padded.copyOf(length)
        } finally {
            padded.fill(0)
        }
    }

    private fun pinHash(pin: ByteArray): ByteArray = FidoCrypto.sha256(pin).copyOf(PIN_HASH_BYTES)

    private fun issueToken(protocol: PinProtocol, permissions: Int, rpId: String?, userPresent: Boolean) {
        protocols.forEach { it.resetToken() }
        token.protocol = protocol.version
        token.permissions = permissions
        token.rpId = rpId
        token.issuedAt = SystemClock.elapsedRealtime()
        token.used = false
        token.userPresent = userPresent
        token.userVerified = true
        token.inUse = true
    }

    private fun tokenInUse(): Boolean {
        if (!token.inUse) return false
        val age = SystemClock.elapsedRealtime() - token.issuedAt
        if (age > MAX_USAGE_MS || (!token.used && age > INITIAL_USAGE_MS)) {
            stopToken()
            return false
        }
        return true
    }

    private fun stopToken() {
        token.protocol = 0
        token.permissions = 0
        token.rpId = null
        token.used = false
        token.userPresent = false
        token.userVerified = false
        token.inUse = false
    }

    private fun authBlocked() = consecutiveMismatches >= MAX_CONSECUTIVE_MISMATCHES

    companion object {
        const val PERMISSION_MC = 0x01
        const val PERMISSION_GA = 0x02
        const val PERMISSION_CM = 0x04
        private const val SUPPORTED_PERMISSIONS = PERMISSION_MC or PERMISSION_GA or PERMISSION_CM
        const val MAX_PIN_RETRIES = 8
        const val MIN_PIN_LENGTH = 4
        private const val MAX_UV_RETRIES = 8
        private const val MAX_PIN_BYTES = 63
        private const val PADDED_PIN_BYTES = 64
        const val PIN_HASH_BYTES = 16
        private const val MAX_CONSECUTIVE_MISMATCHES = 3
        private const val INITIAL_USAGE_MS = 30_000L
        private const val MAX_USAGE_MS = 600_000L
        private const val USER_PRESENT_LIMIT_MS = 30_000L

        private const val PARAM_PROTOCOL = 0x01
        private const val PARAM_SUB_COMMAND = 0x02
        private const val PARAM_KEY_AGREEMENT = 0x03
        private const val PARAM_PIN_UV_AUTH_PARAM = 0x04
        private const val PARAM_NEW_PIN_ENC = 0x05
        private const val PARAM_PIN_HASH_ENC = 0x06
        private const val PARAM_PERMISSIONS = 0x09
        private const val PARAM_RP_ID = 0x0A

        private const val SUB_GET_PIN_RETRIES = 0x01
        private const val SUB_GET_KEY_AGREEMENT = 0x02
        private const val SUB_SET_PIN = 0x03
        private const val SUB_CHANGE_PIN = 0x04
        private const val SUB_GET_PIN_TOKEN = 0x05
        private const val SUB_GET_TOKEN_USING_UV = 0x06
        private const val SUB_GET_UV_RETRIES = 0x07
        private const val SUB_GET_TOKEN_USING_PIN = 0x09

        private const val RESP_KEY_AGREEMENT = 0x01
        private const val RESP_TOKEN = 0x02
        private const val RESP_PIN_RETRIES = 0x03
        private const val RESP_POWER_CYCLE_STATE = 0x04
        private const val RESP_UV_RETRIES = 0x05
    }
}
