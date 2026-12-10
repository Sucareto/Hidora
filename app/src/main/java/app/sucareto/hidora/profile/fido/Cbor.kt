package app.sucareto.hidora.profile.fido

import java.io.ByteArrayOutputStream

class CborException(message: String) : Exception(message)

object Cbor {
    private const val MAJOR_UNSIGNED = 0
    private const val MAJOR_NEGATIVE = 1
    private const val MAJOR_BYTES = 2
    private const val MAJOR_TEXT = 3
    private const val MAJOR_ARRAY = 4
    private const val MAJOR_MAP = 5
    private const val MAJOR_SIMPLE = 7
    private const val SIMPLE_FALSE = 20
    private const val SIMPLE_TRUE = 21
    private const val SIMPLE_NULL = 22
    private const val INFO_UINT8 = 24
    private const val INFO_UINT16 = 25
    private const val INFO_UINT32 = 26
    private const val INFO_UINT64 = 27
    private const val MAX_DEPTH = 8

    fun encode(value: Any?): ByteArray = ByteArrayOutputStream().also { write(it, value) }.toByteArray()

    fun decode(data: ByteArray, offset: Int = 0): Any? {
        val reader = Reader(data, offset)
        val value = reader.read(0)
        if (reader.pos != data.size) throw CborException("trailing bytes")
        return value
    }

    private fun write(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> out.write(MAJOR_SIMPLE shl 5 or SIMPLE_NULL)
            is Boolean -> out.write(MAJOR_SIMPLE shl 5 or if (value) SIMPLE_TRUE else SIMPLE_FALSE)
            is Int -> writeInteger(out, value.toLong())
            is Long -> writeInteger(out, value)
            is ByteArray -> {
                writeHead(out, MAJOR_BYTES, value.size.toLong())
                out.write(value)
            }
            is String -> {
                val bytes = value.toByteArray(Charsets.UTF_8)
                writeHead(out, MAJOR_TEXT, bytes.size.toLong())
                out.write(bytes)
            }
            is List<*> -> {
                writeHead(out, MAJOR_ARRAY, value.size.toLong())
                value.forEach { write(out, it) }
            }
            is Map<*, *> -> {
                val entries = value.entries.map { encode(it.key) to it.value }
                    .sortedWith { a, b -> compareCanonical(a.first, b.first) }
                writeHead(out, MAJOR_MAP, entries.size.toLong())
                entries.forEach { (key, item) ->
                    out.write(key)
                    write(out, item)
                }
            }
            else -> throw CborException("unsupported type ${value::class.java.simpleName}")
        }
    }

    private fun compareCanonical(a: ByteArray, b: ByteArray): Int {
        if (a.size != b.size) return a.size - b.size
        for (i in a.indices) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return 0
    }

    private fun writeInteger(out: ByteArrayOutputStream, value: Long) =
        if (value >= 0) writeHead(out, MAJOR_UNSIGNED, value) else writeHead(out, MAJOR_NEGATIVE, -1 - value)

    private fun writeHead(out: ByteArrayOutputStream, major: Int, length: Long) {
        val type = major shl 5
        when {
            length < INFO_UINT8 -> out.write(type or length.toInt())
            length <= 0xFF -> {
                out.write(type or INFO_UINT8)
                out.write(length.toInt())
            }
            length <= 0xFFFF -> {
                out.write(type or INFO_UINT16)
                writeBigEndian(out, length, 2)
            }
            length <= 0xFFFFFFFFL -> {
                out.write(type or INFO_UINT32)
                writeBigEndian(out, length, 4)
            }
            else -> {
                out.write(type or INFO_UINT64)
                writeBigEndian(out, length, 8)
            }
        }
    }

    private fun writeBigEndian(out: ByteArrayOutputStream, value: Long, bytes: Int) {
        for (i in bytes - 1 downTo 0) out.write((value ushr (8 * i)).toInt() and 0xFF)
    }

    private class Reader(private val data: ByteArray, var pos: Int) {
        fun read(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw CborException("nesting too deep")
            val initial = byte()
            val major = initial ushr 5
            val info = initial and 0x1F
            if (major == MAJOR_SIMPLE) {
                return when (info) {
                    SIMPLE_FALSE -> false
                    SIMPLE_TRUE -> true
                    SIMPLE_NULL -> null
                    else -> throw CborException("unsupported simple value $info")
                }
            }
            val argument = argument(info)
            return when (major) {
                MAJOR_UNSIGNED -> if (argument < 0) throw CborException("integer overflow") else argument
                MAJOR_NEGATIVE -> if (argument < 0) throw CborException("integer overflow") else -1 - argument
                MAJOR_BYTES -> take(length(argument))
                MAJOR_TEXT -> String(take(length(argument)), Charsets.UTF_8)
                MAJOR_ARRAY -> List(length(argument)) { read(depth + 1) }
                MAJOR_MAP -> {
                    val size = length(argument)
                    val map = LinkedHashMap<Any, Any?>(size)
                    repeat(size) {
                        val key = read(depth + 1) ?: throw CborException("null map key")
                        if (key !is Long && key !is String) throw CborException("unsupported map key")
                        map[key] = read(depth + 1)
                        if (map.size != it + 1) throw CborException("duplicate map key")
                    }
                    map
                }
                else -> throw CborException("unsupported major type $major")
            }
        }

        private fun argument(info: Int): Long = when {
            info < INFO_UINT8 -> info.toLong()
            info == INFO_UINT8 -> bigEndian(1)
            info == INFO_UINT16 -> bigEndian(2)
            info == INFO_UINT32 -> bigEndian(4)
            info == INFO_UINT64 -> bigEndian(8)
            else -> throw CborException("indefinite or reserved length")
        }

        private fun length(argument: Long): Int {
            if (argument < 0 || argument > data.size - pos) throw CborException("length exceeds input")
            return argument.toInt()
        }

        private fun bigEndian(bytes: Int): Long {
            var value = 0L
            repeat(bytes) { value = (value shl 8) or byte().toLong() }
            return value
        }

        private fun byte(): Int {
            if (pos >= data.size) throw CborException("unexpected end")
            return data[pos++].toInt() and 0xFF
        }

        private fun take(n: Int): ByteArray = data.copyOfRange(pos, pos + n).also { pos += n }
    }
}
