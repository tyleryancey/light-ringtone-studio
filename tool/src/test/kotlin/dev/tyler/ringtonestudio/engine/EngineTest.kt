package dev.tyler.ringtonestudio.engine

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EngineTest {

    @Test fun renderIsDeterministic() {
        val active = setOf(0 * STEPS + 0, 3 * STEPS + 8)
        val cells = List(ROWS * STEPS) { it in active }
        val sequence = Sequence(cells = cells, scale = Scale.Major, waveform = Waveform.Square, bpm = 110)

        val first = Synth.render(sequence)
        val second = Synth.render(sequence)

        assertContentEquals(first, second)
    }

    @Test fun midiForRowMatchesScaleTablesAndWrapsOctaves() {
        assertEquals(64, midiForRow(2, Scale.MajorPentatonic, 60)) // degree 2 -> offset 4
        assertEquals(69, midiForRow(4, Scale.MajorPentatonic, 60)) // degree 4 -> offset 9
        assertEquals(72, midiForRow(5, Scale.MajorPentatonic, 60)) // wraps: octave 1, degree 0 -> +12+0
        assertEquals(76, midiForRow(7, Scale.MajorPentatonic, 60)) // octave 1, degree 2 -> +12+4

        assertEquals(71, midiForRow(6, Scale.Major, 60)) // degree 6 -> offset 11
        assertEquals(72, midiForRow(7, Scale.Major, 60)) // wraps: octave 1, degree 0

        assertEquals(70, midiForRow(4, Scale.MinorPentatonic, 60)) // degree 4 -> offset 10
        assertEquals(72, midiForRow(5, Scale.MinorPentatonic, 60)) // wraps: octave 1, degree 0

        assertEquals(68, midiForRow(5, Scale.NaturalMinor, 60)) // degree 5 -> offset 8
        assertEquals(72, midiForRow(7, Scale.NaturalMinor, 60)) // wraps: octave 1, degree 0
    }

    @Test fun durationMathMatchesSpecAtBpm90() {
        val step = stepDurationSeconds(90)
        assertTrue(abs(step - 0.16667) < 0.0001, "step=$step")

        val bar = barDurationSeconds(90)
        assertTrue(abs(bar - 2.667) < 0.001, "bar=$bar")

        assertEquals(5, loopsFor(90))

        val samples = Synth.render(Sequence(bpm = 90))
        val expectedPatternSamples = (5 * STEPS * step * SAMPLE_RATE).toInt()
        val expectedTailSamples = (0.25 * SAMPLE_RATE).toInt()
        assertEquals(expectedPatternSamples + expectedTailSamples, samples.size)
    }

    @Test fun clampNeverExceededOnDenseSequence() {
        val cells = List(ROWS * STEPS) { true }
        val sequence = Sequence(cells = cells, bpm = 90)

        val samples = Synth.render(sequence)
        val peak = samples.maxOf { abs(it.toInt()) }

        assertTrue(peak <= 32767, "peak sample magnitude $peak exceeds Int16 range")
        assertTrue(peak > 0, "dense sequence should not render silent")
    }

    @Test fun everyScaleAndWaveformRendersNonSilent() {
        for (scale in Scale.entries) {
            for (waveform in Waveform.entries) {
                val active = (0 until STEPS step 4).map { step -> 0 * STEPS + step }.toSet()
                val cells = List(ROWS * STEPS) { it in active }
                val sequence = Sequence(cells = cells, scale = scale, waveform = waveform, bpm = 90)

                val samples = Synth.render(sequence)
                val samplesRms = rms(samples)

                assertTrue(samplesRms > 0.05, "scale=$scale waveform=$waveform rms=$samplesRms")
            }
        }
    }

    private fun rms(samples: ShortArray): Double {
        val sumSquares = samples.sumOf { val normalized = it / 32768.0; normalized * normalized }
        return sqrt(sumSquares / samples.size)
    }
}
