package app.sucareto.hidora.profile.fido

import android.os.SystemClock
import java.nio.ByteBuffer

class Ctap2(
    private val vault: FidoVault,
    private val userVerification: UserVerification,
    private val gate: PresenceGate,
    private val events: FidoEventSink,
    private val firmwareVersion: Long
) {
    private class HmacSecretRequest(val protocol: PinProtocol, val sharedSecret: SharedSecret, val salts: List<ByteArray>)

    private class PendingAssertion(
        val rpIdHash: ByteArray,
        val clientDataHash: ByteArray,
        val flags: Int,
        val credentials: ArrayDeque<CredentialSource>,
        val includeUserDetails: Boolean,
        val hmacSecret: HmacSecretRequest?,
        var expiresAt: Long
    )

    private val clientPin = ClientPin(vault, gate, { userVerification.offered && userVerification.available }, events)
    private val credentialManagement = CredentialManagement(vault, clientPin, gate, events)
    private var pending: PendingAssertion? = null
    private var poweredUpAt = SystemClock.elapsedRealtime()
    private var selectionBlockedUntil = 0L

    fun powerUp() {
        poweredUpAt = SystemClock.elapsedRealtime()
        vaultReplaced()
    }

    fun vaultReplaced() {
        clientPin.powerUp()
        pending = null
        credentialManagement.clear()
    }

    suspend fun handle(request: ByteArray): ByteArray {
        if (request.isEmpty()) return byteArrayOf(CtapStatus.INVALID_LENGTH.toByte())
        if (!vault.load()) return byteArrayOf(CtapStatus.OTHER.toByte())
        val command = request[0].toInt() and 0xFF
        if (command != CMD_GET_NEXT_ASSERTION) pending = null
        if (command != CMD_CREDENTIAL_MANAGEMENT && command != CMD_CREDENTIAL_MANAGEMENT_PREVIEW) credentialManagement.clear()
        return try {
            val body = when (command) {
                CMD_MAKE_CREDENTIAL -> makeCredential(params(request))
                CMD_GET_ASSERTION -> getAssertion(params(request))
                CMD_GET_INFO -> getInfo()
                CMD_CLIENT_PIN -> clientPin.handle(params(request))
                CMD_RESET -> reset()
                CMD_GET_NEXT_ASSERTION -> getNextAssertion()
                CMD_CREDENTIAL_MANAGEMENT -> credentialManagement.handle(params(request), preview = false)
                CMD_SELECTION -> selection()
                CMD_CREDENTIAL_MANAGEMENT_PREVIEW -> credentialManagement.handle(params(request), preview = true)
                else -> throw CtapException(CtapStatus.INVALID_COMMAND)
            }
            if (body.isEmpty()) byteArrayOf(CtapStatus.OK.toByte()) else byteArrayOf(CtapStatus.OK.toByte()) + Cbor.encode(body)
        } catch (e: CtapException) {
            byteArrayOf(e.status.toByte())
        }
    }

    private fun params(request: ByteArray): Map<*, *> {
        if (request.size < 2) throw CtapException(CtapStatus.MISSING_PARAMETER)
        val decoded = try {
            Cbor.decode(request, 1)
        } catch (_: CborException) {
            throw CtapException(CtapStatus.INVALID_CBOR)
        }
        return decoded as? Map<*, *> ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
    }

    private fun getInfo(): Map<Int, Any> = mapOf(
        INFO_VERSIONS to listOf(VERSION_FIDO_2_0, VERSION_FIDO_2_1_PRE, VERSION_FIDO_2_1),
        INFO_EXTENSIONS to listOf(EXT_CRED_PROTECT, EXT_HMAC_SECRET),
        INFO_AAGUID to AAGUID,
        INFO_OPTIONS to buildMap {
            put(OPTION_PLATFORM, false)
            put(OPTION_RESIDENT_KEY, true)
            put(OPTION_CLIENT_PIN, clientPin.pinSet)
            put(OPTION_USER_PRESENCE, true)
            if (userVerification.offered) {
                put(OPTION_USER_VERIFICATION, clientPin.uvEnabled)
                put(OPTION_UV_TOKEN, true)
            }
            put(OPTION_PIN_UV_AUTH_TOKEN, true)
            put(OPTION_CREDENTIAL_MANAGEMENT, true)
            put(OPTION_CREDENTIAL_MANAGEMENT_PREVIEW, true)
            put(OPTION_MAKE_CRED_UV_NOT_REQUIRED, true)
        },
        INFO_MAX_MSG_SIZE to CtapHid.MAX_MESSAGE_SIZE,
        INFO_PIN_UV_AUTH_PROTOCOLS to clientPin.protocols.map { it.version },
        INFO_MAX_CREDENTIAL_COUNT_IN_LIST to MAX_CREDENTIAL_COUNT_IN_LIST,
        INFO_MAX_CREDENTIAL_ID_LENGTH to FidoVault.MAX_CREDENTIAL_ID_BYTES,
        INFO_TRANSPORTS to listOf(TRANSPORT_USB),
        INFO_ALGORITHMS to CredentialAlgorithm.entries.map { mapOf(CtapField.TYPE to CtapField.PUBLIC_KEY, KEY_ALG to it.coseId) },
        INFO_MIN_PIN_LENGTH to ClientPin.MIN_PIN_LENGTH,
        INFO_FIRMWARE_VERSION to firmwareVersion,
        INFO_REMAINING_DISCOVERABLE_CREDENTIALS to vault.remainingResidents()
    )

    private suspend fun makeCredential(params: Map<*, *>): Map<Int, Any> {
        val clientDataHash = params.bytes(MC_CLIENT_DATA_HASH)
        val rp = params.map(MC_RP)
        val rpId = rp.text(CtapField.ID)
        val user = params.map(MC_USER)
        val userId = user.bytes(CtapField.ID)
        if (userId.size > MAX_USER_ID_BYTES) throw CtapException(CtapStatus.INVALID_LENGTH)
        val userName = truncateName(user.optionalText(CtapField.NAME).orEmpty())
        val algorithms = params.list(MC_PUB_KEY_CRED_PARAMS)
        val excludeList = params.optionalList(MC_EXCLUDE_LIST).orEmpty()
        val extensions = params.optionalMap(MC_EXTENSIONS)
        val options = params.optionalMap(MC_OPTIONS)
        val pinUvAuthParam = params.optionalBytes(MC_PIN_UV_AUTH_PARAM)
        if (pinUvAuthParam?.isEmpty() == true) selectForPin()
        val protocol = pinUvAuthParam?.let { clientPin.protocol(params.optionalLong(MC_PIN_UV_AUTH_PROTOCOL)) }
        val algorithm = chooseAlgorithm(algorithms)
        val uvOption = pinUvAuthParam == null && options?.optionalBool(OPTION_USER_VERIFICATION) == true
        if (uvOption && !clientPin.uvEnabled) throw CtapException(CtapStatus.INVALID_OPTION)
        val residentKey = options?.optionalBool(OPTION_RESIDENT_KEY) ?: false
        if (options?.optionalBool(OPTION_USER_PRESENCE) == false) throw CtapException(CtapStatus.INVALID_OPTION)
        if (clientPin.isProtected && !uvOption && pinUvAuthParam == null && residentKey) throw verificationRequired()
        if (params.raw(MC_ENTERPRISE_ATTESTATION) != null) throw CtapException(CtapStatus.INVALID_PARAMETER)

        var verified = false
        if (pinUvAuthParam != null) {
            checkToken(protocol!!, clientDataHash, pinUvAuthParam, ClientPin.PERMISSION_MC, rpId)
            verified = true
        }
        val rpIdHash = FidoCrypto.rpIdHash(rpId)
        val excluded = listed(excludeList, rpIdHash)
            .firstOrNull { it.credProtect != CredProtect.UV_REQUIRED || verified || uvOption }
        if (excluded != null) {
            if (pinUvAuthParam == null || !clientPin.tokenUserPresent()) {
                val verifyUser = excluded.credProtect == CredProtect.UV_REQUIRED && !verified
                val request = PresenceRequest(PresenceAction.ALREADY_REGISTERED, rpId, userName, verifyUser)
                val result = gate.confirm(request)
                if (result == PresenceResult.CANCELLED || result == PresenceResult.TIMEOUT) checkPresence(request, result)
                if (verifyUser && result != PresenceResult.VERIFIED) throw CtapException(CtapStatus.OPERATION_DENIED)
            }
            throw CtapException(CtapStatus.CREDENTIAL_EXCLUDED)
        }
        if (residentKey && vault.remainingResidents() == 0 &&
            vault.residents(rpIdHash).none { it.userId.contentEquals(userId) }) {
            throw CtapException(CtapStatus.KEY_STORE_FULL)
        }

        if (uvOption) {
            gate.require(PresenceRequest(PresenceAction.REGISTER, rpId, userName, verifyUser = true))
            verified = true
        } else if (pinUvAuthParam == null || !clientPin.tokenUserPresent()) {
            gate.require(PresenceRequest(PresenceAction.REGISTER, rpId, userName, verifyUser = false))
        }
        clientPin.consumeTokenFlags()

        val credProtect = (extensions?.raw(EXT_CRED_PROTECT) as? Long)
            ?.takeIf { it in CredProtect.UV_OPTIONAL.toLong()..CredProtect.UV_REQUIRED.toLong() }?.toInt()
        val hmacSecretRequested = extensions?.raw(EXT_HMAC_SECRET) == true
        val extensionOutput = buildMap<String, Any> {
            credProtect?.let { put(EXT_CRED_PROTECT, it) }
            if (hmacSecretRequested) put(EXT_HMAC_SECRET, true)
        }
        val effectiveProtect = credProtect ?: CredProtect.UV_OPTIONAL
        val privateKey = algorithm.generate()
        val credentialId = if (residentKey) {
            vault.newResidentId().also { id ->
                val stored = vault.addResident(ResidentCredential(
                    id = id,
                    algorithm = algorithm,
                    privateKey = privateKey,
                    credProtect = effectiveProtect,
                    rpId = rpId,
                    rpName = truncateName(rp.optionalText(CtapField.NAME).orEmpty()),
                    userId = userId,
                    userName = userName,
                    displayName = truncateName(user.optionalText(CtapField.DISPLAY_NAME).orEmpty()),
                    created = System.currentTimeMillis(),
                    imported = false,
                    hmacSecret = hmacSecretRequested
                ))
                if (!stored) throw CtapException(CtapStatus.KEY_STORE_FULL)
            }
        } else {
            vault.wrap(rpIdHash, algorithm, effectiveProtect, hmacSecretRequested, privateKey)
        }
        val publicKey = algorithm.publicKey(privateKey)
        val attested = ByteBuffer.allocate(AAGUID.size + Short.SIZE_BYTES + credentialId.size + publicKey.size)
            .put(AAGUID).putShort(credentialId.size.toShort()).put(credentialId).put(publicKey).array()
        val flags = FLAG_USER_PRESENT or (if (verified) FLAG_USER_VERIFIED else 0) or FLAG_ATTESTED or backupFlags(null)
        val authData = authenticatorData(rpIdHash, flags, attested, extensionOutput)
        events.record(FidoEventType.REGISTERED, rpId)
        return mapOf(
            MC_RESP_FMT to FORMAT_PACKED,
            MC_RESP_AUTH_DATA to authData,
            MC_RESP_ATT_STMT to mapOf(KEY_ALG to algorithm.coseId, ATT_SIG to algorithm.sign(privateKey, authData + clientDataHash))
        )
    }

    private suspend fun getAssertion(params: Map<*, *>): Map<Int, Any> {
        val rpId = params.text(GA_RP_ID)
        val clientDataHash = params.bytes(GA_CLIENT_DATA_HASH)
        val allowList = params.optionalList(GA_ALLOW_LIST).orEmpty()
        val extensions = params.optionalMap(GA_EXTENSIONS)
        val options = params.optionalMap(GA_OPTIONS)
        val pinUvAuthParam = params.optionalBytes(GA_PIN_UV_AUTH_PARAM)
        if (pinUvAuthParam?.isEmpty() == true) selectForPin()
        val protocol = pinUvAuthParam?.let { clientPin.protocol(params.optionalLong(GA_PIN_UV_AUTH_PROTOCOL)) }
        val uvOption = pinUvAuthParam == null && options?.optionalBool(OPTION_USER_VERIFICATION) == true
        if (uvOption && !clientPin.uvEnabled) throw CtapException(CtapStatus.INVALID_OPTION)
        if (options?.containsKey(OPTION_RESIDENT_KEY) == true) throw CtapException(CtapStatus.UNSUPPORTED_OPTION)
        val userPresence = options?.optionalBool(OPTION_USER_PRESENCE) ?: true
        val hmacInput = extensions?.optionalMap(EXT_HMAC_SECRET)
        if (hmacInput != null && !userPresence) throw CtapException(CtapStatus.UNSUPPORTED_OPTION)

        var verified = false
        if (pinUvAuthParam != null) {
            checkToken(protocol!!, clientDataHash, pinUvAuthParam, ClientPin.PERMISSION_GA, rpId)
            verified = true
        }
        val canVerify = verified || uvOption
        val rpIdHash = FidoCrypto.rpIdHash(rpId)
        val credentials = if (allowList.isNotEmpty()) {
            listOfNotNull(listed(allowList, rpIdHash).firstOrNull { it.credProtect != CredProtect.UV_REQUIRED || canVerify })
        } else {
            vault.residents(rpIdHash)
                .filter { it.credProtect == CredProtect.UV_OPTIONAL || canVerify }
                .map { it.source() }
        }
        if (credentials.isEmpty()) throw CtapException(CtapStatus.NO_CREDENTIALS)
        val hmacSecret = hmacInput?.let(::hmacSecretRequest)

        var present = false
        val userName = credentials.singleOrNull()?.resident?.userName
        if (uvOption) {
            gate.require(PresenceRequest(PresenceAction.SIGN_IN, rpId, userName, verifyUser = true))
            verified = true
            present = true
        } else if (userPresence) {
            if (pinUvAuthParam == null || !clientPin.tokenUserPresent()) {
                gate.require(PresenceRequest(PresenceAction.SIGN_IN, rpId, userName, verifyUser = false))
            }
            present = true
        }
        if (present) clientPin.consumeTokenFlags()
        val flags = (if (present) FLAG_USER_PRESENT else 0) or (if (verified) FLAG_USER_VERIFIED else 0)
        events.record(if (present) FidoEventType.SIGNED_IN else FidoEventType.SILENT_SIGN_IN, rpId)

        if (allowList.isNotEmpty()) {
            return assertion(rpIdHash, clientDataHash, flags, credentials.first(), includeUserDetails = false, hmacSecret, count = null)
        }
        val includeUserDetails = verified && credentials.size > 1
        val queue = ArrayDeque(credentials)
        val first = queue.removeFirst()
        if (queue.isNotEmpty()) {
            pending = PendingAssertion(rpIdHash, clientDataHash, flags, queue, includeUserDetails, hmacSecret,
                SystemClock.elapsedRealtime() + NEXT_ASSERTION_TIMEOUT_MS)
        }
        return assertion(rpIdHash, clientDataHash, flags, first, includeUserDetails, hmacSecret,
            count = credentials.size.takeIf { it > 1 })
    }

    private fun getNextAssertion(): Map<Int, Any> {
        val state = pending ?: throw CtapException(CtapStatus.NOT_ALLOWED)
        val now = SystemClock.elapsedRealtime()
        if (now > state.expiresAt) {
            pending = null
            throw CtapException(CtapStatus.NOT_ALLOWED)
        }
        val next = state.credentials.removeFirst()
        if (state.credentials.isEmpty()) pending = null else state.expiresAt = now + NEXT_ASSERTION_TIMEOUT_MS
        return assertion(state.rpIdHash, state.clientDataHash, state.flags, next, state.includeUserDetails, state.hmacSecret, count = null)
    }

    private fun assertion(
        rpIdHash: ByteArray,
        clientDataHash: ByteArray,
        flags: Int,
        credential: CredentialSource,
        includeUserDetails: Boolean,
        hmacSecret: HmacSecretRequest?,
        count: Int?
    ): Map<Int, Any> {
        val extensionOutput = buildMap<String, Any> {
            if (hmacSecret != null && credential.hmacSecret) {
                val credRandom = vault.hmacSecret(credential.id, flags and FLAG_USER_VERIFIED != 0)
                val output = hmacSecret.salts.fold(ByteArray(0)) { acc, salt -> acc + FidoCrypto.hmacSha256(credRandom, salt) }
                put(EXT_HMAC_SECRET, hmacSecret.protocol.encrypt(hmacSecret.sharedSecret, output))
            }
        }
        val resident = credential.resident
        val authData = authenticatorData(rpIdHash, flags or backupFlags(resident), null, extensionOutput)
        return buildMap {
            put(GA_RESP_CREDENTIAL, credentialDescriptor(credential.id))
            put(GA_RESP_AUTH_DATA, authData)
            put(GA_RESP_SIGNATURE, credential.algorithm.sign(credential.privateKey, authData + clientDataHash))
            if (resident != null) put(GA_RESP_USER, resident.userEntity(includeUserDetails))
            if (count != null) put(GA_RESP_COUNT, count)
        }
    }

    private suspend fun reset(): Map<Int, Any> {
        if (SystemClock.elapsedRealtime() - poweredUpAt > RESET_WINDOW_MS) throw CtapException(CtapStatus.NOT_ALLOWED)
        gate.require(PresenceRequest(PresenceAction.RESET, null, null, verifyUser = userVerification.available))
        vault.reset()
        events.record(FidoEventType.RESET, null)
        return emptyMap()
    }

    private suspend fun selection(): Map<Int, Any> {
        requireSelection()
        return emptyMap()
    }

    private suspend fun selectForPin(): Nothing {
        requireSelection()
        throw CtapException(if (clientPin.pinSet) CtapStatus.PIN_INVALID else CtapStatus.PIN_NOT_SET)
    }

    private suspend fun requireSelection() {
        if (SystemClock.elapsedRealtime() < selectionBlockedUntil) throw CtapException(CtapStatus.OPERATION_DENIED)
        val request = PresenceRequest(PresenceAction.SELECT, null, null, verifyUser = false)
        val result = gate.confirm(request)
        if (result == PresenceResult.DENIED || result == PresenceResult.TIMEOUT) {
            selectionBlockedUntil = SystemClock.elapsedRealtime() + SELECTION_BLOCK_MS
        }
        checkPresence(request, result)
    }

    private fun verificationRequired() =
        CtapException(if (clientPin.pinSet) CtapStatus.PUAT_REQUIRED else CtapStatus.OPERATION_DENIED)

    private fun checkToken(protocol: PinProtocol, clientDataHash: ByteArray, param: ByteArray, permission: Int, rpId: String) {
        if (!clientPin.verifyToken(protocol, clientDataHash, param)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        if (!clientPin.tokenHasPermission(permission)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        clientPin.tokenRpId?.let { if (it != rpId) throw CtapException(CtapStatus.PIN_AUTH_INVALID) }
        if (!clientPin.tokenUserVerified()) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        clientPin.bindTokenRpId(rpId)
    }

    private fun chooseAlgorithm(entries: List<*>): CredentialAlgorithm {
        var chosen: CredentialAlgorithm? = null
        for (entry in entries) {
            val map = entry as? Map<*, *> ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
            val type = map.text(CtapField.TYPE)
            val alg = map.long(KEY_ALG)
            if (chosen == null && type == CtapField.PUBLIC_KEY) chosen = CredentialAlgorithm.fromCose(alg)
        }
        return chosen ?: throw CtapException(CtapStatus.UNSUPPORTED_ALGORITHM)
    }

    private fun hmacSecretRequest(input: Map<*, *>): HmacSecretRequest {
        val peer = input.map(HMAC_KEY_AGREEMENT)
        val saltEnc = input.bytes(HMAC_SALT_ENC)
        val saltAuth = input.bytes(HMAC_SALT_AUTH)
        val protocol = clientPin.protocol(input.optionalLong(HMAC_PIN_UV_AUTH_PROTOCOL) ?: PinProtocol.ONE.toLong())
        val shared = protocol.decapsulate(peer)
        if (!protocol.verify(shared, saltEnc, saltAuth)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        val salts = protocol.decrypt(shared, saltEnc) ?: throw CtapException(CtapStatus.INVALID_PARAMETER)
        if (salts.size != SALT_BYTES && salts.size != SALT_BYTES * 2) throw CtapException(CtapStatus.INVALID_PARAMETER)
        return HmacSecretRequest(protocol, shared, salts.toList().chunked(SALT_BYTES).map { it.toByteArray() })
    }

    private fun descriptorId(descriptor: Any?): ByteArray? {
        val map = descriptor as? Map<*, *> ?: throw CtapException(CtapStatus.CBOR_UNEXPECTED_TYPE)
        if (map.optionalText(CtapField.TYPE) != CtapField.PUBLIC_KEY) return null
        return map.optionalBytes(CtapField.ID)
    }

    private fun listed(descriptors: List<*>, rpIdHash: ByteArray): Sequence<CredentialSource> =
        descriptors.asSequence().mapNotNull { descriptorId(it) }.mapNotNull { vault.find(rpIdHash, it) }

    private fun backupFlags(resident: ResidentCredential?): Int =
        FLAG_BACKUP_ELIGIBLE or if (resident?.imported == true || vault.backedUp()) FLAG_BACKUP_STATE else 0

    private fun authenticatorData(rpIdHash: ByteArray, flags: Int, attested: ByteArray?, extensions: Map<String, Any>): ByteArray {
        val encodedExtensions = if (extensions.isEmpty()) null else Cbor.encode(extensions)
        val allFlags = flags or if (encodedExtensions != null) FLAG_EXTENSIONS else 0
        return ByteBuffer.allocate(rpIdHash.size + 1 + Int.SIZE_BYTES + (attested?.size ?: 0) + (encodedExtensions?.size ?: 0))
            .put(rpIdHash).put(allFlags.toByte()).putInt(SIGN_COUNT)
            .apply {
                attested?.let(::put)
                encodedExtensions?.let(::put)
            }
            .array()
    }

    companion object {
        private val AAGUID = byteArrayOf(
            0x80.toByte(), 0xEB.toByte(), 0x0A, 0x13, 0xB9.toByte(), 0xE6.toByte(), 0xF3.toByte(), 0x60,
            0xBB.toByte(), 0xEB.toByte(), 0xA7.toByte(), 0x68, 0x10, 0x7C, 0x52, 0x87.toByte()
        )
        private const val VERSION_FIDO_2_0 = "FIDO_2_0"
        private const val VERSION_FIDO_2_1_PRE = "FIDO_2_1_PRE"
        private const val VERSION_FIDO_2_1 = "FIDO_2_1"
        private const val TRANSPORT_USB = "usb"
        private const val FORMAT_PACKED = "packed"
        private const val SIGN_COUNT = 0
        private const val MAX_USER_ID_BYTES = 64
        private const val MAX_CREDENTIAL_COUNT_IN_LIST = 16
        private const val NEXT_ASSERTION_TIMEOUT_MS = 30_000L
        const val RESET_WINDOW_MS = 10_000L
        private const val SELECTION_BLOCK_MS = 10_000L
        private const val SALT_BYTES = 32

        private const val CMD_MAKE_CREDENTIAL = 0x01
        private const val CMD_GET_ASSERTION = 0x02
        private const val CMD_GET_INFO = 0x04
        private const val CMD_CLIENT_PIN = 0x06
        private const val CMD_RESET = 0x07
        private const val CMD_GET_NEXT_ASSERTION = 0x08
        private const val CMD_CREDENTIAL_MANAGEMENT = 0x0A
        private const val CMD_SELECTION = 0x0B
        private const val CMD_CREDENTIAL_MANAGEMENT_PREVIEW = 0x41

        private const val FLAG_USER_PRESENT = 0x01
        private const val FLAG_USER_VERIFIED = 0x04
        private const val FLAG_BACKUP_ELIGIBLE = 0x08
        private const val FLAG_BACKUP_STATE = 0x10
        private const val FLAG_ATTESTED = 0x40
        private const val FLAG_EXTENSIONS = 0x80

        private const val INFO_VERSIONS = 0x01
        private const val INFO_EXTENSIONS = 0x02
        private const val INFO_AAGUID = 0x03
        private const val INFO_OPTIONS = 0x04
        private const val INFO_MAX_MSG_SIZE = 0x05
        private const val INFO_PIN_UV_AUTH_PROTOCOLS = 0x06
        private const val INFO_MAX_CREDENTIAL_COUNT_IN_LIST = 0x07
        private const val INFO_MAX_CREDENTIAL_ID_LENGTH = 0x08
        private const val INFO_TRANSPORTS = 0x09
        private const val INFO_ALGORITHMS = 0x0A
        private const val INFO_MIN_PIN_LENGTH = 0x0D
        private const val INFO_FIRMWARE_VERSION = 0x0E
        private const val INFO_REMAINING_DISCOVERABLE_CREDENTIALS = 0x14

        private const val OPTION_PLATFORM = "plat"
        private const val OPTION_RESIDENT_KEY = "rk"
        private const val OPTION_CLIENT_PIN = "clientPin"
        private const val OPTION_USER_PRESENCE = "up"
        private const val OPTION_USER_VERIFICATION = "uv"
        private const val OPTION_PIN_UV_AUTH_TOKEN = "pinUvAuthToken"
        private const val OPTION_CREDENTIAL_MANAGEMENT = "credMgmt"
        private const val OPTION_CREDENTIAL_MANAGEMENT_PREVIEW = "credentialMgmtPreview"
        private const val OPTION_MAKE_CRED_UV_NOT_REQUIRED = "makeCredUvNotRqd"
        private const val OPTION_UV_TOKEN = "uvToken"

        private const val EXT_CRED_PROTECT = "credProtect"
        private const val EXT_HMAC_SECRET = "hmac-secret"
        private const val HMAC_KEY_AGREEMENT = 0x01
        private const val HMAC_SALT_ENC = 0x02
        private const val HMAC_SALT_AUTH = 0x03
        private const val HMAC_PIN_UV_AUTH_PROTOCOL = 0x04

        private const val MC_CLIENT_DATA_HASH = 0x01
        private const val MC_RP = 0x02
        private const val MC_USER = 0x03
        private const val MC_PUB_KEY_CRED_PARAMS = 0x04
        private const val MC_EXCLUDE_LIST = 0x05
        private const val MC_EXTENSIONS = 0x06
        private const val MC_OPTIONS = 0x07
        private const val MC_PIN_UV_AUTH_PARAM = 0x08
        private const val MC_PIN_UV_AUTH_PROTOCOL = 0x09
        private const val MC_ENTERPRISE_ATTESTATION = 0x0A
        private const val MC_RESP_FMT = 0x01
        private const val MC_RESP_AUTH_DATA = 0x02
        private const val MC_RESP_ATT_STMT = 0x03

        private const val GA_RP_ID = 0x01
        private const val GA_CLIENT_DATA_HASH = 0x02
        private const val GA_ALLOW_LIST = 0x03
        private const val GA_EXTENSIONS = 0x04
        private const val GA_OPTIONS = 0x05
        private const val GA_PIN_UV_AUTH_PARAM = 0x06
        private const val GA_PIN_UV_AUTH_PROTOCOL = 0x07
        private const val GA_RESP_CREDENTIAL = 0x01
        private const val GA_RESP_AUTH_DATA = 0x02
        private const val GA_RESP_SIGNATURE = 0x03
        private const val GA_RESP_USER = 0x04
        private const val GA_RESP_COUNT = 0x05

        private const val KEY_ALG = "alg"
        private const val ATT_SIG = "sig"
    }
}
