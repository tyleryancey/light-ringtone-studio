package dev.tyler.ringtonestudio.engine

import java.io.ByteArrayOutputStream

object WavCodec {
    fun encode(samples: ShortArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val dataLen = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataLen)

        fun le16(v: Int) {
            out.write(v)
            out.write(v shr 8)
        }

        fun le32(v: Int) {
            out.write(v)
            out.write(v shr 8)
            out.write(v shr 16)
            out.write(v shr 24)
        }

        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        le32(36 + dataLen)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        le32(16) // fmt chunk size
        le16(1) // PCM
        le16(1) // mono
        le32(sampleRate)
        le32(sampleRate * 2) // byteRate = sampleRate * blockAlign
        le16(2) // blockAlign
        le16(16) // bits per sample
        out.write("data".toByteArray(Charsets.US_ASCII))
        le32(dataLen)
        for (sample in samples) le16(sample.toInt())

        return out.toByteArray()
    }
}
