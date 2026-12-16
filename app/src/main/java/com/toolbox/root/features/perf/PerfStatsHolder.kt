package com.toolbox.root.features.perf

import android.content.Context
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

data class OverlayConfig(
    val showFps: Boolean = true,
    val showCpu: Boolean = false,
    val showGpu: Boolean = false,
    val showPower: Boolean = false
)

object PerfStatsHolder {
    private const val PREFS = "perf_overlay_prefs"

    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning: StateFlow<Boolean> = _overlayRunning.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _lastSummary = MutableStateFlow<FpsRecordSummary?>(null)
    val lastSummary: StateFlow<FpsRecordSummary?> = _lastSummary.asStateFlow()

    private val _fpsHistory = MutableStateFlow<List<Float>>(emptyList())
    val fpsHistory: StateFlow<List<Float>> = _fpsHistory.asStateFlow()

    private val _powerHistory = MutableStateFlow<List<Float>>(emptyList())
    val powerHistory: StateFlow<List<Float>> = _powerHistory.asStateFlow()

    private val _overlayConfig = MutableStateFlow(OverlayConfig())
    val overlayConfig: StateFlow<OverlayConfig> = _overlayConfig.asStateFlow()

    fun loadConfig(context: Context): OverlayConfig {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cfg = OverlayConfig(
            showFps = sp.getBoolean("show_fps", true),
            showCpu = sp.getBoolean("show_cpu", false),
            showGpu = sp.getBoolean("show_gpu", false),
            showPower = sp.getBoolean("show_power", false)
        )
        _overlayConfig.value = cfg
        return cfg
    }

    fun updateConfig(context: Context, cfg: OverlayConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("show_fps", cfg.showFps)
            .putBoolean("show_cpu", cfg.showCpu)
            .putBoolean("show_gpu", cfg.showGpu)
            .putBoolean("show_power", cfg.showPower)
            .apply()
        _overlayConfig.value = cfg
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }

    fun setRecording(recording: Boolean) {
        _isRecording.value = recording
    }

    fun updateSummary(summary: FpsRecordSummary, samples: List<Float>) {
        _lastSummary.value = summary
        _fpsHistory.value = samples
    }

    fun appendPowerSample(watts: Float) {
        val list = _powerHistory.value.toMutableList()
        list.add(watts)
        if (list.size > 240) list.removeAt(0)
        _powerHistory.value = list
    }
}
