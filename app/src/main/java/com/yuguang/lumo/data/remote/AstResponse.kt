package com.yuguang.lumo.data.remote

/** Safe status only. Server descriptions, authentication values and transcript text never enter errors. */
internal class AstServerFailure(val code: Int?) : Exception()

/** Strict response parsing keeps truncated protocol data out of the network-retry path. */
internal object AstResponse {
    const val MAX_BYTES = 256 * 1024 + 256
    private const val MAX_TEXT_BYTES = 16 * 1024
    private const val SUCCESS = 20_000_000

    fun decode(data: ByteArray): AstEvent? {
        require(data.size in 1..MAX_BYTES)
        val fields = readFields(data)
        val rawEvent = fields.singleOrNull { it.number == 2 }
        require(rawEvent != null && rawEvent.bytes == null && rawEvent.varint in 1..Int.MAX_VALUE.toLong())
        val event = rawEvent.varint.toInt()
        require(fields.count { it.number == 1 } <= 1)
        val metadata = fields.firstOrNull { it.number == 1 }?.let { readFields(requireNotNull(it.bytes)) }.orEmpty()
        val codes = metadata.filter { it.bytes == null && it.varint in 20_000_000L..99_999_999L }
            .map { it.varint.toInt() }.distinct()
        require(codes.size < 2)
        val code = codes.singleOrNull() ?: metadata.firstOrNull {
            it.bytes == null && (it.varint in 1_000L..19_999_999L || (it.number == 1 && it.varint in 400L..599L))
        }
            ?.varint?.toInt()
        if (event == 153 || (code != null && code != SUCCESS)) throw AstServerFailure(code)

        fun bytes(number: Int) = fields.firstOrNull { it.number == number }?.let { requireNotNull(it.bytes) }
        return when (event) {
            150 -> AstEvent.Started
            152 -> AstEvent.Finished
            250 -> AstEvent.Quiet
            352 -> {
                val pcm = bytes(3) ?: return null
                require(pcm.size % 2 == 0)
                if (pcm.isEmpty()) null else AstEvent.Audio(pcm)
            }
            651, 652, 654, 655 -> {
                // Empty or omitted protobuf strings mean silence, not an instruction to clear prior captions.
                val encoded = bytes(4) ?: return null
                require(encoded.size <= MAX_TEXT_BYTES)
                if (encoded.isEmpty()) return null
                val text = encoded.decodeToString(throwOnInvalidSequence = true)
                when (event) {
                    651 -> AstEvent.SourcePartial(text)
                    652 -> AstEvent.SourceFinal(text)
                    654 -> AstEvent.TargetPartial(text)
                    else -> AstEvent.TargetFinal(text)
                }
            }
            else -> null // Ignore well-formed extension events.
        }
    }

    // The shared ProtoReader tolerates an incomplete trailing field. An AST response must
    // instead be a complete envelope: neither stream bytes nor a malformed status can be retried.
    private fun readFields(bytes: ByteArray): List<ProtoField> {
        var index = 0
        fun number(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                require(index < bytes.size)
                val current = bytes[index++].toInt() and 0xff
                require(shift < 63 || current <= 1)
                value = value or ((current and 0x7f).toLong() shl shift)
                if (current and 0x80 == 0) return value
            }
            error("Malformed AST field")
        }
        val fields = ArrayList<ProtoField>(4)
        while (index < bytes.size) {
            val key = number()
            require(key in 8L..0xffff_ffffL && fields.size < 128)
            val field = (key ushr 3).toInt()
            when ((key and 7L).toInt()) {
                0 -> fields += ProtoField(field, varint = number())
                2 -> {
                    val length = number()
                    require(length in 0L..(bytes.size - index).toLong())
                    val end = index + length.toInt()
                    fields += ProtoField(field, bytes = bytes.copyOfRange(index, end))
                    index = end
                }
                1 -> index += 8
                5 -> index += 4
                else -> error("Unsupported AST field")
            }
            require(index <= bytes.size)
        }
        return fields
    }
}
