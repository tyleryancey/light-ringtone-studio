package dev.tyler.ringtonestudio.engine

import kotlinx.serialization.Serializable
import kotlin.math.ceil

const val ROWS = 8
const val STEPS = 16

val VALID_BPMS = listOf(70, 90, 110, 130)

@Serializable
enum class Waveform { Sine, Triangle, Square }

fun stepDurationSeconds(bpm: Int): Double = 60.0 / bpm / 4.0

fun barDurationSeconds(bpm: Int): Double = stepDurationSeconds(bpm) * STEPS

fun loopsFor(bpm: Int, targetSeconds: Double = 12.0): Int =
    ceil(targetSeconds / barDurationSeconds(bpm)).toInt()

fun midiForRow(row: Int, scale: Scale, rootMidi: Int): Int {
    val degreeCount = scale.offsets.size
    val octave = row / degreeCount
    val degree = row % degreeCount
    return rootMidi + octave * 12 + scale.offsets[degree]
}

@Serializable
data class Sequence(
    // List, not BooleanArray: a data class's auto-generated copy()/equals() only shallow-copies
    // fields, and BooleanArray is mutable, so a copy() would alias the same array as the
    // original. An immutable List<Boolean> (built via List(n){...}/listOf, never mutableListOf)
    // makes that aliasing structurally impossible and gets correct equals()/hashCode() for free.
    val cells: List<Boolean> = List(ROWS * STEPS) { false },
    val scale: Scale = Scale.MajorPentatonic,
    val rootMidi: Int = 60,
    val bpm: Int = 90,
    val waveform: Waveform = Waveform.Sine,
) {
    init {
        require(cells.size == ROWS * STEPS) { "cells must have ${ROWS * STEPS} entries, got ${cells.size}" }
        require(bpm in VALID_BPMS) { "bpm must be one of $VALID_BPMS, got $bpm" }
    }

    // Derived, not stored: loops always matches bpm (Timing spec — never independently
    // user-editable) and this way .copy(bpm = ...) can't desync it from the ~12s target.
    val loops: Int get() = loopsFor(bpm)

    fun isActive(row: Int, step: Int): Boolean = cells[row * STEPS + step]
}
