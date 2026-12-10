package app.sucareto.hidora.profile.fido

class CredentialManagement(
    private val vault: FidoVault,
    private val clientPin: ClientPin,
    private val gate: PresenceGate,
    private val events: FidoEventSink
) {
    private var rpQueue: ArrayDeque<ResidentCredential>? = null
    private var credentialQueue: ArrayDeque<ResidentCredential>? = null

    fun clear() {
        rpQueue = null
        credentialQueue = null
    }

    suspend fun handle(params: Map<*, *>, preview: Boolean): Map<Int, Any> {
        val subCommand = params.int(PARAM_SUB_COMMAND)
        when (subCommand) {
            SUB_ENUMERATE_RPS_NEXT -> return nextRp()
            SUB_ENUMERATE_CREDENTIALS_NEXT -> return nextCredential(includeTotal = false)
        }
        clear()
        if (subCommand !in AUTHENTICATED_SUB_COMMANDS) throw CtapException(CtapStatus.INVALID_SUBCOMMAND)
        val subParams = params.optionalMap(PARAM_SUB_COMMAND_PARAMS)
        val authParam = params.optionalBytes(PARAM_PIN_UV_AUTH_PARAM) ?: throw CtapException(CtapStatus.PUAT_REQUIRED)
        val protocol = clientPin.protocol(params.optionalLong(PARAM_PIN_UV_AUTH_PROTOCOL))
        val message = byteArrayOf(subCommand.toByte()) + (subParams?.let(Cbor::encode) ?: ByteArray(0))
        if (!clientPin.verifyToken(protocol, message, authParam)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        if (!preview && !clientPin.tokenHasPermission(ClientPin.PERMISSION_CM)) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        val tokenRpId = clientPin.tokenRpId
        return when (subCommand) {
            SUB_GET_METADATA -> {
                if (tokenRpId != null) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
                mapOf(RESP_EXISTING_COUNT to vault.allResidents().size, RESP_REMAINING_COUNT to vault.remainingResidents())
            }
            SUB_ENUMERATE_RPS_BEGIN -> {
                if (tokenRpId != null) throw CtapException(CtapStatus.PIN_AUTH_INVALID)
                val rps = vault.allResidents().distinctBy { it.rpId }.sortedBy { it.rpId }
                if (rps.isEmpty()) throw CtapException(CtapStatus.NO_CREDENTIALS)
                rpQueue = ArrayDeque(rps)
                nextRp() + (RESP_TOTAL_RPS to rps.size)
            }
            SUB_ENUMERATE_CREDENTIALS_BEGIN -> {
                val rpIdHash = (subParams ?: throw CtapException(CtapStatus.MISSING_PARAMETER)).bytes(SUB_PARAM_RP_ID_HASH)
                checkTokenRp(tokenRpId, rpIdHash)
                val credentials = vault.residents(rpIdHash)
                if (credentials.isEmpty()) throw CtapException(CtapStatus.NO_CREDENTIALS)
                credentialQueue = ArrayDeque(credentials)
                nextCredential(includeTotal = true)
            }
            SUB_DELETE_CREDENTIAL -> {
                val credential = credentialFor(subParams ?: throw CtapException(CtapStatus.MISSING_PARAMETER), tokenRpId)
                if (!clientPin.tokenUserPresent()) {
                    gate.require(PresenceRequest(PresenceAction.DELETE, credential.rpId, credential.userName, verifyUser = false))
                }
                vault.deleteResident(credential.id)
                events.record(FidoEventType.CREDENTIAL_DELETED, credential.rpId)
                emptyMap()
            }
            SUB_UPDATE_USER -> {
                val params = subParams ?: throw CtapException(CtapStatus.MISSING_PARAMETER)
                val credential = credentialFor(params, tokenRpId)
                val user = params.map(SUB_PARAM_USER)
                if (!user.bytes(CtapField.ID).contentEquals(credential.userId)) throw CtapException(CtapStatus.INVALID_PARAMETER)
                vault.updateUser(
                    credential.id,
                    truncateName(user.optionalText(CtapField.NAME).orEmpty()),
                    truncateName(user.optionalText(CtapField.DISPLAY_NAME).orEmpty())
                )
                events.record(FidoEventType.CREDENTIAL_UPDATED, credential.rpId)
                emptyMap()
            }
            else -> throw CtapException(CtapStatus.INVALID_SUBCOMMAND)
        }
    }

    private fun credentialFor(subParams: Map<*, *>, tokenRpId: String?): ResidentCredential {
        val descriptor = subParams.map(SUB_PARAM_CREDENTIAL_ID)
        val credential = vault.resident(descriptor.bytes(CtapField.ID)) ?: throw CtapException(CtapStatus.NO_CREDENTIALS)
        checkTokenRp(tokenRpId, credential.rpIdHash)
        return credential
    }

    private fun checkTokenRp(tokenRpId: String?, rpIdHash: ByteArray) {
        if (tokenRpId != null && !FidoCrypto.rpIdHash(tokenRpId).contentEquals(rpIdHash)) {
            throw CtapException(CtapStatus.PIN_AUTH_INVALID)
        }
    }

    private fun nextRp(): Map<Int, Any> {
        val queue = rpQueue ?: throw CtapException(CtapStatus.NOT_ALLOWED)
        val next = queue.removeFirstOrNull() ?: throw CtapException(CtapStatus.NOT_ALLOWED)
        if (queue.isEmpty()) rpQueue = null
        return mapOf(
            RESP_RP to buildMap {
                put(CtapField.ID, next.rpId)
                if (next.rpName.isNotEmpty()) put(CtapField.NAME, next.rpName)
            },
            RESP_RP_ID_HASH to next.rpIdHash
        )
    }

    private fun nextCredential(includeTotal: Boolean): Map<Int, Any> {
        val queue = credentialQueue ?: throw CtapException(CtapStatus.NOT_ALLOWED)
        val total = queue.size
        val next = queue.removeFirstOrNull() ?: throw CtapException(CtapStatus.NOT_ALLOWED)
        if (queue.isEmpty()) credentialQueue = null
        return buildMap {
            put(RESP_USER, next.userEntity(withDetails = true))
            put(RESP_CREDENTIAL_ID, credentialDescriptor(next.id))
            put(RESP_PUBLIC_KEY, next.algorithm.publicKeyMap(next.privateKey))
            if (includeTotal) put(RESP_TOTAL_CREDENTIALS, total)
            put(RESP_CRED_PROTECT, next.credProtect)
        }
    }

    private companion object {
        const val PARAM_SUB_COMMAND = 0x01
        const val PARAM_SUB_COMMAND_PARAMS = 0x02
        const val PARAM_PIN_UV_AUTH_PROTOCOL = 0x03
        const val PARAM_PIN_UV_AUTH_PARAM = 0x04

        const val SUB_GET_METADATA = 0x01
        const val SUB_ENUMERATE_RPS_BEGIN = 0x02
        const val SUB_ENUMERATE_RPS_NEXT = 0x03
        const val SUB_ENUMERATE_CREDENTIALS_BEGIN = 0x04
        const val SUB_ENUMERATE_CREDENTIALS_NEXT = 0x05
        const val SUB_DELETE_CREDENTIAL = 0x06
        const val SUB_UPDATE_USER = 0x07
        val AUTHENTICATED_SUB_COMMANDS = setOf(
            SUB_GET_METADATA, SUB_ENUMERATE_RPS_BEGIN, SUB_ENUMERATE_CREDENTIALS_BEGIN, SUB_DELETE_CREDENTIAL, SUB_UPDATE_USER
        )

        const val SUB_PARAM_RP_ID_HASH = 0x01
        const val SUB_PARAM_CREDENTIAL_ID = 0x02
        const val SUB_PARAM_USER = 0x03

        const val RESP_EXISTING_COUNT = 0x01
        const val RESP_REMAINING_COUNT = 0x02
        const val RESP_RP = 0x03
        const val RESP_RP_ID_HASH = 0x04
        const val RESP_TOTAL_RPS = 0x05
        const val RESP_USER = 0x06
        const val RESP_CREDENTIAL_ID = 0x07
        const val RESP_PUBLIC_KEY = 0x08
        const val RESP_TOTAL_CREDENTIALS = 0x09
        const val RESP_CRED_PROTECT = 0x0A
    }
}
