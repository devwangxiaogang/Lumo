package com.yuguang.lumo.data.remote

/**
 * Negotiated compact AST wire codec (4-bit IMA ADPCM, 16 kHz mono) for the phone <-> Lumo gateway hop.
 * Cuts uplink and downlink speech bandwidth 4x (~8 KB/s vs 32 KB/s) so each 80 ms frame fits inside
 * a single TCP segment on lossy high-RTT mobile/international links.
 */
internal object AstWireCodec {
    const val HEADER = "X-Lumo-Ast-Wire"
    const val ADPCM_V1 = "adpcm-v1"
    const val OP_AUDIO: Byte = 0x01
    const val OP_TTS: Byte = 0x02
    const val OP_MUTE: Byte = 0x03

    internal val INDEX_TABLE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)
    internal val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
        12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    fun muteFrame(muted: Boolean): ByteArray = byteArrayOf(OP_MUTE, if (muted) 0 else 1)

    fun decodeTtsFrame(frame: ByteArray, maxPcmBytes: Int = AstResponse.MAX_BYTES): ByteArray {
        require(frame.size >= 5 && frame[0] == OP_TTS) { "Invalid compact TTS frame" }
        return decodeBlock(frame, 1, frame.size - 1, maxPcmBytes)
    }

    fun decodeBlock(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
        maxPcmBytes: Int = AstResponse.MAX_BYTES,
    ): ByteArray {
        require(length >= 4 && offset >= 0 && offset + length <= data.size) { "Short ADPCM block" }
        var idx = data[offset + 2].toInt() and 0xff
        require(idx <= 88) { "Invalid ADPCM step index" }
        val flags = data[offset + 3].toInt() and 0xff
        require(flags <= 1) { "Invalid ADPCM flags" }
        val packedLen = length - 4
        require(!(packedLen == 0 && flags != 0)) { "Invalid empty ADPCM tail" }
        val samples = 1 + packedLen * 2 - flags
        val pcmLen = samples * 2
        require(pcmLen in 2..maxPcmBytes) { "ADPCM decoded length out of range" }
        if (flags == 1) {
            require((data[offset + length - 1].toInt() and 0xf0) == 0) { "Non-zero ADPCM padding nibble" }
        }
        val pcm = ByteArray(pcmLen)
        var predictor = ((data[offset + 1].toInt() shl 8) or (data[offset].toInt() and 0xff))
        pcm[0] = predictor.toByte()
        pcm[1] = (predictor ushr 8).toByte()
        val packedBase = offset + 4
        for (s in 1 until samples) {
            val nibblePos = s - 1
            val packed = data[packedBase + (nibblePos ushr 1)].toInt() and 0xff
            val code = if ((nibblePos and 1) == 0) (packed and 0x0f) else (packed ushr 4)
            val step = STEP_TABLE[idx]
            var delta = step ushr 3
            if ((code and 4) != 0) delta += step
            if ((code and 2) != 0) delta += step ushr 1
            if ((code and 1) != 0) delta += step ushr 2
            predictor = (if ((code and 8) != 0) predictor - delta else predictor + delta)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            idx = (idx + INDEX_TABLE[code]).coerceIn(0, 88)
            pcm[s * 2] = predictor.toByte()
            pcm[s * 2 + 1] = (predictor ushr 8).toByte()
        }
        return pcm
    }
}

internal class ImaAdpcmEncoder {
    var stepIndex: Int = 0
        private set

    fun encodeAudioFrame(pcm: ByteArray): ByteArray = encode(pcm, prefix = AstWireCodec.OP_AUDIO)

    fun encodeBlock(pcm: ByteArray): ByteArray = encode(pcm, prefix = null)

    private fun encode(pcm: ByteArray, prefix: Byte?): ByteArray {
        require(pcm.size >= 2 && pcm.size % 2 == 0) { "Invalid PCM length for ADPCM" }
        val samples = pcm.size / 2
        val remaining = samples - 1
        val packedLen = (remaining + 1) / 2
        val head = if (prefix != null) 1 else 0
        val out = ByteArray(head + 4 + packedLen)
        if (prefix != null) out[0] = prefix
        var predictor = (pcm[1].toInt() shl 8) or (pcm[0].toInt() and 0xff)
        var idx = stepIndex.coerceIn(0, 88)
        out[head] = predictor.toByte()
        out[head + 1] = (predictor ushr 8).toByte()
        out[head + 2] = idx.toByte()
        out[head + 3] = if ((remaining and 1) == 1) 1 else 0
        val packedBase = head + 4
        for (s in 1 until samples) {
            val sample = (pcm[s * 2 + 1].toInt() shl 8) or (pcm[s * 2].toInt() and 0xff)
            val step = AstWireCodec.STEP_TABLE[idx]
            var diff = sample - predictor
            var code = 0
            if (diff < 0) {
                code = 8
                diff = -diff
            }
            var delta = step ushr 3
            if (diff >= step) {
                code = code or 4
                diff -= step
                delta += step
            }
            if (diff >= (step ushr 1)) {
                code = code or 2
                diff -= step ushr 1
                delta += step ushr 1
            }
            if (diff >= (step ushr 2)) {
                code = code or 1
                delta += step ushr 2
            }
            predictor = (if ((code and 8) != 0) predictor - delta else predictor + delta)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            idx = (idx + AstWireCodec.INDEX_TABLE[code]).coerceIn(0, 88)
            val nibblePos = s - 1
            val pos = packedBase + (nibblePos ushr 1)
            if ((nibblePos and 1) == 0) out[pos] = code.toByte()
            else out[pos] = (out[pos].toInt() or (code shl 4)).toByte()
        }
        stepIndex = idx
        return out
    }
}
