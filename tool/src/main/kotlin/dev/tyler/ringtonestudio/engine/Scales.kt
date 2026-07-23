package dev.tyler.ringtonestudio.engine

import kotlinx.serialization.Serializable

@Serializable
enum class Scale(val offsets: IntArray) {
    MajorPentatonic(intArrayOf(0, 2, 4, 7, 9)),
    MinorPentatonic(intArrayOf(0, 3, 5, 7, 10)),
    Major(intArrayOf(0, 2, 4, 5, 7, 9, 11)),
    NaturalMinor(intArrayOf(0, 2, 3, 5, 7, 8, 10)),
}
