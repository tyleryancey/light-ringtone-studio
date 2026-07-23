package dev.tyler.ringtonestudio.engine

import kotlin.test.Test
import kotlin.test.assertContentEquals

class WavCodecTest {

    @Test fun encodeProducesFieldExactHeaderAndSamples() {
        val samples = shortArrayOf(0, 1, -1, 32767, -32768)
        val wav = WavCodec.encode(samples, sampleRate = 22050)

        val expected = byteArrayOf(
            // "RIFF"
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            // 36 + dataLen(10) = 46, u32 LE
            46, 0, 0, 0,
            // "WAVE"
            'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
            // "fmt "
            'f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte(),
            // fmt chunk size = 16, u32 LE
            16, 0, 0, 0,
            // PCM = 1, u16 LE
            1, 0,
            // mono = 1, u16 LE
            1, 0,
            // sampleRate = 22050 (0x5622), u32 LE
            0x22, 0x56, 0, 0,
            // byteRate = 44100 (0xAC44), u32 LE
            0x44.toByte(), 0xAC.toByte(), 0, 0,
            // blockAlign = 2, u16 LE
            2, 0,
            // bitsPerSample = 16, u16 LE
            16, 0,
            // "data"
            'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(),
            // dataLen = 10, u32 LE
            10, 0, 0, 0,
            // samples, s16 LE
            0, 0,
            1, 0,
            0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0x7F,
            0x00, 0x80.toByte(),
        )

        assertContentEquals(expected, wav)
    }
}
