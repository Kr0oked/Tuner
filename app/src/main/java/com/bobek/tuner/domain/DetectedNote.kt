/*
 * This file is part of Tuner.
 * Copyright (C) 2026 Philipp Bobek <philipp.bobek@mailbox.org>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Tuner is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.bobek.tuner.domain

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
private const val A4_MIDI = 69

private val SOLFEGE_NAMES =
    mapOf(
        "C" to "Do",
        "C#" to "Do♯",
        "D" to "Ré",
        "D#" to "Ré♯",
        "E" to "Mi",
        "F" to "Fa",
        "F#" to "Fa♯",
        "G" to "Sol",
        "G#" to "Sol♯",
        "A" to "La",
        "A#" to "La♯",
        "B" to "Si",
    )

const val DEFAULT_REFERENCE_PITCH = 440
const val MIN_REFERENCE_PITCH = 410
const val MAX_REFERENCE_PITCH = 480

data class DetectedNote(
    val name: String,
    val octave: Int,
    val frequency: Float,
    val cents: Int,
) {
    fun isSameNote(other: DetectedNote?): Boolean = other != null && name == other.name && octave == other.octave

    companion object {
        fun fromFrequency(frequency: Float, referencePitch: Double = DEFAULT_REFERENCE_PITCH.toDouble()): DetectedNote {
            val midiExact = 12.0 * log2(frequency / referencePitch) + A4_MIDI
            val midiRounded = midiExact.roundToInt()
            val noteIndex = ((midiRounded % 12) + 12) % 12
            val octave = (midiRounded / 12) - 1
            val noteFreq = referencePitch * 2.0.pow((midiRounded - A4_MIDI) / 12.0)
            val cents = (1200.0 * log2(frequency / noteFreq)).roundToInt().coerceIn(-50, 50)
            return DetectedNote(
                name = NOTE_NAMES[noteIndex],
                octave = octave,
                frequency = frequency,
                cents = cents,
            )
        }
    }
}

fun DetectedNote.displayName(solfegeNotation: Boolean): String =
    if (solfegeNotation) SOLFEGE_NAMES[name] ?: name else name
