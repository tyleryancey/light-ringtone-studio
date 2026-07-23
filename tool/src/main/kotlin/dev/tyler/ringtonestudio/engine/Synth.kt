package dev.tyler.ringtonestudio.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

const val SAMPLE_RATE = 22050

private const val TAIL_SECONDS = 0.25
private const val ATTACK_SECONDS = 0.005
private const val RELEASE_SECONDS = 0.040
private const val SQUARE_LOWPASS_COEFFICIENT = 0.35

object Synth {

    fun render(sequence: Sequence, sampleRate: Int = SAMPLE_RATE): ShortArray {
        val stepSeconds = stepDurationSeconds(sequence.bpm)
        val patternSamples = (sequence.loops * STEPS * stepSeconds * sampleRate).toInt()
        val tailSamples = (TAIL_SECONDS * sampleRate).toInt()
        val totalSamples = patternSamples + tailSamples

        val mix = DoubleArray(totalSamples)
        renderNotes(mix, sequence, stepSeconds, sampleRate)

        val masterGain = masterGainFor(sequence)
        for (i in 0 until patternSamples) {
            mix[i] = (mix[i] * masterGain).coerceIn(-1.0, 1.0)
        }

        applyFadeOut(mix, patternSamples, tailSamples)

        return ShortArray(totalSamples) { i ->
            (mix[i] * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun renderNotes(mix: DoubleArray, sequence: Sequence, stepSeconds: Double, sampleRate: Int) {
        for (loop in 0 until sequence.loops) {
            for (step in 0 until STEPS) {
                val globalStep = loop * STEPS + step
                val stepStart = (globalStep * stepSeconds * sampleRate).toInt()
                val stepEnd = ((globalStep + 1) * stepSeconds * sampleRate).toInt()
                val stepLength = stepEnd - stepStart
                for (row in 0 until ROWS) {
                    if (!sequence.isActive(row, step)) continue
                    val midi = midiForRow(row, sequence.scale, sequence.rootMidi)
                    val freq = 440.0 * Math.pow(2.0, (midi - 69) / 12.0)
                    renderNote(mix, stepStart, stepLength, freq, sequence.waveform, sampleRate)
                }
            }
        }
    }

    private fun renderNote(
        mix: DoubleArray,
        startSample: Int,
        lengthSamples: Int,
        freqHz: Double,
        waveform: Waveform,
        sampleRate: Int,
    ) {
        val attackSamples = (ATTACK_SECONDS * sampleRate).toInt()
        val releaseSamples = (RELEASE_SECONDS * sampleRate).toInt()
        var lowpassState = 0.0

        for (i in 0 until lengthSamples) {
            val t = i.toDouble() / sampleRate
            val phase = freqHz * t

            val raw = when (waveform) {
                Waveform.Sine -> sin(2.0 * PI * phase)
                Waveform.Triangle -> triangleWave(phase)
                Waveform.Square -> {
                    lowpassState += SQUARE_LOWPASS_COEFFICIENT * (squareWave(phase) - lowpassState)
                    lowpassState
                }
            }

            val envelope = when {
                i < attackSamples -> (i + 1).toDouble() / attackSamples
                i >= lengthSamples - releaseSamples -> {
                    val releaseIndex = i - (lengthSamples - releaseSamples)
                    1.0 - (releaseIndex + 1).toDouble() / releaseSamples
                }
                else -> 1.0
            }

            val idx = startSample + i
            if (idx in mix.indices) mix[idx] += raw * envelope
        }
    }

    private fun triangleWave(phase: Double): Double {
        val p = phase - floor(phase)
        return if (p < 0.5) 4.0 * p - 1.0 else 3.0 - 4.0 * p
    }

    private fun squareWave(phase: Double): Double {
        val p = phase - floor(phase)
        return if (p < 0.5) 1.0 else -1.0
    }

    private fun masterGainFor(sequence: Sequence): Double {
        val maxSimultaneous = (0 until STEPS).maxOf { step ->
            (0 until ROWS).count { row -> sequence.isActive(row, step) }
        }
        return 0.8 / maxOf(1, ceil(sqrt(maxSimultaneous.toDouble())).toInt())
    }

    private fun applyFadeOut(mix: DoubleArray, patternSamples: Int, tailSamples: Int) {
        val fadeSamples = minOf(tailSamples, patternSamples)
        for (i in 0 until fadeSamples) {
            val idx = patternSamples - fadeSamples + i
            val fadeMultiplier = 1.0 - (i + 1).toDouble() / fadeSamples
            mix[idx] *= fadeMultiplier
        }
    }
}
