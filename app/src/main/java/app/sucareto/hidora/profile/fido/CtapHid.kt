package app.sucareto.hidora.profile.fido

import app.sucareto.hidora.core.gadget.hidDescriptor
import java.nio.ByteBuffer

class CtapHidMessage(val channel: Int, val command: Int, val payload: ByteArray)

object CtapHid {
    const val PACKET_SIZE = 64
    const val BROADCAST_CHANNEL = -1
    private const val INIT_HEADER = 7
    private const val CONT_HEADER = 5
    private const val INIT_PAYLOAD = PACKET_SIZE - INIT_HEADER
    private const val CONT_PAYLOAD = PACKET_SIZE - CONT_HEADER
    private const val MAX_SEQUENCE = 0x7F
    const val MAX_MESSAGE_SIZE = INIT_PAYLOAD + (MAX_SEQUENCE + 1) * CONT_PAYLOAD
    private const val INIT_FLAG = 0x80

    const val CMD_PING = 0x81
    const val CMD_INIT = 0x86
    const val CMD_WINK = 0x88
    const val CMD_CBOR = 0x90
    const val CMD_CANCEL = 0x91
    const val CMD_KEEPALIVE = 0xBB
    const val CMD_ERROR = 0xBF

    const val ERR_INVALID_CMD = 0x01
    const val ERR_INVALID_LEN = 0x03
    const val ERR_INVALID_SEQ = 0x04
    const val ERR_MSG_TIMEOUT = 0x05
    const val ERR_CHANNEL_BUSY = 0x06
    const val ERR_INVALID_CHANNEL = 0x0B

    const val KEEPALIVE_PROCESSING = 1
    const val KEEPALIVE_UP_NEEDED = 2

    const val INIT_NONCE_BYTES = 8
    const val PROTOCOL_VERSION = 2
    const val DEVICE_VERSION_MAJOR = 1
    const val DEVICE_VERSION_MINOR = 0
    const val DEVICE_VERSION_BUILD = 0
    const val CAPABILITY_WINK = 0x01
    const val CAPABILITY_CBOR = 0x04
    const val CAPABILITY_NMSG = 0x08
    private const val DEVICE_VERSION_BYTES = 3
    const val INIT_RESPONSE_BYTES = INIT_NONCE_BYTES + Int.SIZE_BYTES + Byte.SIZE_BYTES + DEVICE_VERSION_BYTES + Byte.SIZE_BYTES

    val DESCRIPTOR: ByteArray = hidDescriptor(
        """
        06 D0 F1
        09 01
        A1 01
        09 20 15 00 26 FF 00 75 08 95 40 81 02
        09 21 15 00 26 FF 00 75 08 95 40 91 02
        C0
        """
    )

    fun packets(channel: Int, command: Int, payload: ByteArray): List<ByteArray> {
        require(payload.size <= MAX_MESSAGE_SIZE) { "message too large: ${payload.size}" }
        val packets = mutableListOf<ByteArray>()
        val first = ByteBuffer.allocate(PACKET_SIZE).putInt(channel).put(command.toByte()).putShort(payload.size.toShort())
        first.put(payload, 0, minOf(INIT_PAYLOAD, payload.size))
        packets += first.array()
        var offset = INIT_PAYLOAD
        var sequence = 0
        while (offset < payload.size) {
            val size = minOf(CONT_PAYLOAD, payload.size - offset)
            packets += ByteBuffer.allocate(PACKET_SIZE).putInt(channel).put(sequence++.toByte()).put(payload, offset, size).array()
            offset += size
        }
        return packets
    }

    class Assembler {
        sealed interface Result {
            data object Pending : Result
            class Complete(val message: CtapHidMessage) : Result
            class Error(val channel: Int, val code: Int) : Result
            class Busy(val channel: Int) : Result
            data object Ignored : Result
        }

        private var channel = 0
        private var command = 0
        private var buffer = ByteArray(0)
        private var received = 0
        private var sequence = 0
        var lastPacketAt = 0L
            private set

        val isAssembling: Boolean get() = command != 0

        val currentChannel: Int get() = channel

        fun reset() {
            command = 0
            received = 0
        }

        fun accept(packet: ByteArray, now: Long): Result {
            if (packet.size < CONT_HEADER) return Result.Ignored
            val wrapped = ByteBuffer.wrap(packet)
            val packetChannel = wrapped.int
            val head = wrapped.get().toInt() and 0xFF
            if (head and INIT_FLAG != 0) {
                if (packet.size < INIT_HEADER) return Result.Ignored
                val length = wrapped.short.toInt() and 0xFFFF
                if (head == CMD_INIT || head == CMD_CANCEL) {
                    if (length > INIT_PAYLOAD || packet.size < INIT_HEADER + length) return Result.Error(packetChannel, ERR_INVALID_LEN)
                    if (head == CMD_INIT && isAssembling && packetChannel == channel) reset()
                    return Result.Complete(CtapHidMessage(packetChannel, head, packet.copyOfRange(INIT_HEADER, INIT_HEADER + length)))
                }
                if (isAssembling && packetChannel != channel) return Result.Busy(packetChannel)
                if (isAssembling) {
                    reset()
                    return Result.Error(packetChannel, ERR_INVALID_SEQ)
                }
                if (length > MAX_MESSAGE_SIZE) return Result.Error(packetChannel, ERR_INVALID_LEN)
                channel = packetChannel
                command = head
                buffer = ByteArray(length)
                received = minOf(length, packet.size - INIT_HEADER)
                packet.copyInto(buffer, 0, INIT_HEADER, INIT_HEADER + received)
                sequence = 0
                lastPacketAt = now
                return finishIfComplete()
            }
            if (!isAssembling || packetChannel != channel) return Result.Ignored
            if (head != sequence) {
                reset()
                return Result.Error(packetChannel, ERR_INVALID_SEQ)
            }
            sequence++
            val size = minOf(buffer.size - received, packet.size - CONT_HEADER)
            packet.copyInto(buffer, received, CONT_HEADER, CONT_HEADER + size)
            received += size
            lastPacketAt = now
            return finishIfComplete()
        }

        private fun finishIfComplete(): Result {
            if (received < buffer.size) return Result.Pending
            val message = CtapHidMessage(channel, command, buffer)
            reset()
            return Result.Complete(message)
        }
    }
}
