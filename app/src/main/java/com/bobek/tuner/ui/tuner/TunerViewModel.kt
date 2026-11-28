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

package com.bobek.tuner.ui.tuner

import android.Manifest.permission.RECORD_AUDIO
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder.AudioSource
import androidx.annotation.RequiresPermission
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bobek.tuner.domain.DEFAULT_REFERENCE_PITCH
import com.bobek.tuner.domain.DetectedNote
import com.bobek.tuner.domain.PitchDetector
import com.bobek.tuner.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import jakarta.inject.Inject
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed class TunerState {
    object Idle : TunerState()

    /** [inputLevel] is the current microphone loudness, normalized to 0..1 on a dBFS scale. */
    data class Listening(val note: DetectedNote?, val inputLevel: Float = 0f) : TunerState()
}

interface ITunerViewModel {

    fun getTunerStateFlow(): StateFlow<TunerState>

    fun getReferencePitchFlow(): StateFlow<Int>

    fun setReferencePitch(referencePitch: Int)

    fun getSolfegeNotationFlow(): StateFlow<Boolean>

    fun setSolfegeNotation(solfegeNotation: Boolean)

    @RequiresPermission(RECORD_AUDIO) fun startListening()

    fun stopListening()
}

// internal (not private) so tests can reuse these production constants instead of a duplicated copy.
internal const val SAMPLE_RATE = 44100
internal const val ANALYSIS_SIZE = 4096
internal const val FREQUENCY_SMOOTHING_ALPHA = 0.7f
internal const val NOTE_CONFIRMATION_FRAMES = 3
internal const val ONSET_ENERGY_RATIO = 2.5f
internal const val ONSET_MIN_RMS = 0.01f
internal const val INPUT_LEVEL_MIN_DBFS = -60f
internal const val INPUT_LEVEL_MAX_DBFS = -10f

private val SETTINGS_DEBOUNCE = 1.seconds

@HiltViewModel
@OptIn(FlowPreview::class)
class TunerViewModel
@Inject
constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel(), ITunerViewModel {

    private val tunerStateFlow = MutableStateFlow<TunerState>(TunerState.Idle)
    private val referencePitchFlow = MutableStateFlow(DEFAULT_REFERENCE_PITCH)
    private val solfegeNotationFlow = MutableStateFlow(false)

    private var recordingJob: Job? = null

    init {
        viewModelScope.launch { initFromSettings() }
        viewModelScope.launch {
            referencePitchFlow.drop(1).debounce(SETTINGS_DEBOUNCE).collect { settingsRepository.setReferencePitch(it) }
        }
        viewModelScope.launch {
            solfegeNotationFlow.drop(1).debounce(SETTINGS_DEBOUNCE).collect {
                settingsRepository.setSolfegeNotation(it)
            }
        }
    }

    private suspend fun initFromSettings() {
        settingsRepository.getReferencePitch().firstOrNull()?.let { referencePitchFlow.value = it }
        settingsRepository.getSolfegeNotation().firstOrNull()?.let { solfegeNotationFlow.value = it }
    }

    override fun getTunerStateFlow() = tunerStateFlow

    override fun getReferencePitchFlow(): StateFlow<Int> = referencePitchFlow

    override fun setReferencePitch(referencePitch: Int) {
        referencePitchFlow.value = referencePitch
    }

    override fun getSolfegeNotationFlow(): StateFlow<Boolean> = solfegeNotationFlow

    override fun setSolfegeNotation(solfegeNotation: Boolean) {
        solfegeNotationFlow.value = solfegeNotation
    }

    @RequiresPermission(RECORD_AUDIO)
    override fun startListening() {
        if (recordingJob?.isActive == true) return
        tunerStateFlow.value = TunerState.Listening(null)
        recordingJob = viewModelScope.launch(Dispatchers.IO) { recordSession() }
    }

    @RequiresPermission(RECORD_AUDIO)
    private suspend fun recordSession() {
        val record =
            createAudioRecord()
                ?: run {
                    tunerStateFlow.value = TunerState.Idle
                    return
                }

        record.startRecording()

        val smoothing = FrequencySmoothing(FREQUENCY_SMOOTHING_ALPHA)
        val gate = NoteConfirmationGate(NOTE_CONFIRMATION_FRAMES)
        val onsetDetector = OnsetDetector(ONSET_ENERGY_RATIO, ONSET_MIN_RMS)
        val buffer = FloatArray(ANALYSIS_SIZE)

        try {
            while (currentCoroutineContext().isActive) {
                val read = record.read(buffer, 0, ANALYSIS_SIZE, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    val rms = rootMeanSquare(buffer)
                    val level = inputLevel(rms)
                    tunerStateFlow.value =
                        if (onsetDetector.isOnset(rms)) {
                            // Skip pitch detection on the attack transient but keep the level live.
                            val previousNote = (tunerStateFlow.value as? TunerState.Listening)?.note
                            TunerState.Listening(previousNote, level)
                        } else {
                            val frequency = PitchDetector.detect(buffer, SAMPLE_RATE)
                            val note =
                                smoothing.process(frequency)?.let {
                                    DetectedNote.fromFrequency(it, referencePitchFlow.value.toDouble())
                                }
                            TunerState.Listening(gate.process(note), level)
                        }
                }
            }
        } finally {
            record.stop()
            record.release()
            tunerStateFlow.value = TunerState.Idle
        }
    }

    override fun stopListening() {
        recordingJob?.cancel()
        recordingJob = null
    }

    override fun onCleared() {
        stopListening()
    }

    @RequiresPermission(RECORD_AUDIO)
    private fun createAudioRecord(): AudioRecord? {
        val minBufferBytes =
            AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
        val bufferBytes = maxOf(minBufferBytes, ANALYSIS_SIZE * Float.SIZE_BYTES * 2)
        val record =
            AudioRecord(
                AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
                bufferBytes,
            )
        return if (record.state == AudioRecord.STATE_INITIALIZED) record
        else {
            record.release()
            null
        }
    }
}

class ComposeTunerViewModel(
    val tunerState: TunerState = TunerState.Listening(null),
    referencePitch: Int = DEFAULT_REFERENCE_PITCH,
    solfegeNotation: Boolean = false,
) : ITunerViewModel {
    private val referencePitchFlow = MutableStateFlow(referencePitch)
    private val solfegeNotationFlow = MutableStateFlow(solfegeNotation)

    override fun getTunerStateFlow() = MutableStateFlow(tunerState)

    override fun getReferencePitchFlow(): StateFlow<Int> = referencePitchFlow

    override fun setReferencePitch(referencePitch: Int) {
        referencePitchFlow.value = referencePitch
    }

    override fun getSolfegeNotationFlow(): StateFlow<Boolean> = solfegeNotationFlow

    override fun setSolfegeNotation(solfegeNotation: Boolean) {
        solfegeNotationFlow.value = solfegeNotation
    }

    override fun startListening() = Unit

    override fun stopListening() = Unit
}

/**
 * Detects the sudden rise in signal energy caused by a fresh pluck, so its noisy attack transient can be excluded from
 * pitch detection.
 */
internal class OnsetDetector(private val energyRatio: Float, private val minRms: Float) {

    private var previousRms = 0f

    /** Returns true if [buffer] is significantly louder than the previous call's buffer. */
    fun isOnset(buffer: FloatArray): Boolean = isOnset(rootMeanSquare(buffer))

    /** Like [isOnset], for a buffer whose RMS the caller has already computed. */
    fun isOnset(rms: Float): Boolean {
        val onset = rms > minRms && rms > previousRms * energyRatio
        previousRms = rms
        return onset
    }
}

internal fun rootMeanSquare(buffer: FloatArray): Float {
    var sumOfSquares = 0f
    for (sample in buffer) sumOfSquares += sample * sample
    return sqrt(sumOfSquares / buffer.size)
}

/**
 * Maps an RMS amplitude to a 0..1 loudness level on a logarithmic (dBFS) scale, so the UI can show that the microphone
 * is live even for sounds too quiet or noisy to yield a note.
 */
internal fun inputLevel(rms: Float): Float {
    if (rms <= 0f) return 0f
    val dbfs = 20f * log10(rms)
    return ((dbfs - INPUT_LEVEL_MIN_DBFS) / (INPUT_LEVEL_MAX_DBFS - INPUT_LEVEL_MIN_DBFS)).coerceIn(0f, 1f)
}

internal class FrequencySmoothing(private val alpha: Float) {

    private var smoothed: Float? = null

    fun process(frequency: Float?): Float? {
        smoothed =
            if (frequency != null) {
                smoothed?.let { alpha * frequency + (1 - alpha) * it } ?: frequency
            } else {
                null
            }
        return smoothed
    }
}

internal class NoteConfirmationGate(private val confirmationFrames: Int) {

    private var confirmedNote: DetectedNote? = null
    private var candidateNote: DetectedNote? = null
    private var candidateFrameCount = 0

    fun process(note: DetectedNote?): DetectedNote? {
        when {
            note == null -> reset()
            note.isSameNote(confirmedNote) -> confirmedNote = note
            note.isSameNote(candidateNote) -> {
                candidateFrameCount++
                if (candidateFrameCount >= confirmationFrames) {
                    confirmedNote = note
                    candidateNote = null
                    candidateFrameCount = 0
                }
            }

            else -> {
                candidateNote = note
                candidateFrameCount = 1
            }
        }
        return confirmedNote
    }

    private fun reset() {
        confirmedNote = null
        candidateNote = null
        candidateFrameCount = 0
    }
}
