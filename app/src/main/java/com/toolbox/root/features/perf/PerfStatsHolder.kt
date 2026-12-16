package com.toolbox.root.features.perf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class FpsRecordSummary(
    val fileName: String,
    val sampleCount: Int,
    val avgFps: Float,
    val minFps: Float,
    val maxFps: Float,
    val low1PercentFps: Float
)

object PerfStatsHolder {
    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning: StateFlow<Boolean> = _overlayRunning.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _lastSummary = MutableStateFlow<FpsRecordSummary?>(null)
    val lastSummary: StateFlow<FpsRecordSummary?> = _lastSummary.asStateFlow()

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }

    fun setRecording(recording: Boolean) {
        _isRecording.value = recording
    }

    fun updateSummary(summary: FpsRecordSummary) {
        _lastSummary.value = summary
    }
}
