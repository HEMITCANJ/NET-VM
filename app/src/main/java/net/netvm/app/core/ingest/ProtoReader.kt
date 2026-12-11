package net.netvm.app.core.ingest

/** Thrown when a protobuf stream is truncated or structurally invalid. */
class ProtoException(message: String) : Exception(message)

/**
 * Minimal, allocation-free protobuf wire-format reader.
 *
 * NETVM only ever needs to *read* the Android OTA payload manifest, so pulling in a full protobuf
 * runtime (and its codegen) for one message would be disproportionate. This reads exactly the wire
 * types the payload format uses: varints, length-delimited fields and fixed-width numbers.
 *
 * Deliberately `internal`: it is an implementation detail of the payload parser.
 */
internal class ProtoReader(private val data: ByteArray) {

    var position: Int = 0
        private set

    val remaining: Int get() = data.size - position

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (position >= data.size) {
                throw ProtoException("varint truncated at byte $position")
            }
            val b = data[position].toInt() and 0xFF
            position++
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw ProtoException("varint longer than 64 bits at byte $position")
        }
    }

    /** Returns the packed field number and wire type of the next tag. */
    fun readTag(): Pair<Int, Int> {
        val tag = readVarint()
        val fieldNumber = (tag ushr 3).toInt()
        val wireType = (tag and 0x7).toInt()
        if (fieldNumber <= 0) throw ProtoException("invalid field number $fieldNumber at ${position - 1}")
        return fieldNumber to wireType
    }

    fun readLengthDelimited(): ByteArray {
        val length = readVarint()
        if (length < 0 || length > remaining) {
            throw ProtoException("length-delimited field claims $length bytes, only $remaining left")
        }
        val start = position
        position += length.toInt()
        return data.copyOfRange(start, position)
    }

    fun readFixed64(): Long {
        if (remaining < 8) throw ProtoException("fixed64 truncated at byte $position")
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((data[position + i].toLong() and 0xFF) shl (8 * i))
        }
        position += 8
        return value
    }

    fun readFixed32(): Int {
        if (remaining < 4) throw ProtoException("fixed32 truncated at byte $position")
        var value = 0
        for (i in 0 until 4) {
            value = value or ((data[position + i].toInt() and 0xFF) shl (8 * i))
        }
        position += 4
        return value
    }

    /** Consumes whatever the wire type describes, so an unknown field never desynchronises the reader. */
    fun skipField(wireType: Int) {
        when (wireType) {
            WIRETYPE_VARINT -> readVarint()
            WIRETYPE_FIXED64 -> readFixed64()
            WIRETYPE_LENGTH_DELIMITED -> readLengthDelimited()
            WIRETYPE_FIXED32 -> readFixed32()
            WIRETYPE_START_GROUP -> skipGroup(0)
            else -> throw ProtoException("unsupported wire type $wireType at byte $position")
        }
    }

    private fun skipGroup(depth: Int) {
        if (depth > MAX_GROUP_DEPTH) throw ProtoException("group nesting too deep")
        while (true) {
            if (position >= data.size) throw ProtoException("unterminated group")
            val (fieldNumber, wireType) = readTag()
            if (wireType == WIRETYPE_END_GROUP) return
            if (wireType == WIRETYPE_START_GROUP) skipGroup(depth + 1) else skipField(wireType)
            // fieldNumber is intentionally unused: groups are skipped wholesale.
            @Suppress("UNUSED_EXPRESSION")
            fieldNumber
        }
    }

    companion object {
        const val WIRETYPE_VARINT = 0
        const val WIRETYPE_FIXED64 = 1
        const val WIRETYPE_LENGTH_DELIMITED = 2
        const val WIRETYPE_START_GROUP = 3
        const val WIRETYPE_END_GROUP = 4
        const val WIRETYPE_FIXED32 = 5

        private const val MAX_GROUP_DEPTH = 16
    }
}
