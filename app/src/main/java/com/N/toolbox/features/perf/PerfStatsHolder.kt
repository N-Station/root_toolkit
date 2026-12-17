package com.N.toolbox.features.perf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.N.toolbox.features.global.ToolboxMonitorService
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

    const val ACTION_BATTERY_SAMPLE = "com.N.toolbox.sync.BATTERY_SAMPLE"
    const val ACTION_MONITOR_STATE = "com.N.toolbox.sync.MONITOR_STATE"
    const val ACTION_OVERLAY_STATE = "com.N.toolbox.sync.OVERLAY_STATE"
    const val ACTION_FPS_SUMMARY = "com.N.toolbox.sync.FPS_SUMMARY"

    private var receiverRegistered = false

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

    private val _tempHistory = MutableStateFlow<List<Float>>(emptyList())
    val tempHistory: StateFlow<List<Float>> = _tempHistory.asStateFlow()

    private val _batteryTimestamps = MutableStateFlow<List<Long>>(emptyList())
    val batteryTimestamps: StateFlow<List<Long>> = _batteryTimestamps.asStateFlow()

    private val _overlayConfig = MutableStateFlow(OverlayConfig())
    val overlayConfig: StateFlow<OverlayConfig> = _overlayConfig.asStateFlow()

    fun registerSyncReceiver(context: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        val appCtx = context.applicationContext
        val filter = IntentFilter().apply {
            addAction(ACTION_BATTERY_SAMPLE)
            addAction(ACTION_MONITOR_STATE)
            addAction(ACTION_OVERLAY_STATE)
            addAction(ACTION_FPS_SUMMARY)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                when (intent.action) {
                    ACTION_BATTERY_SAMPLE -> {
                        val tempC = intent.getFloatExtra("tempC", 0f)
                        val watts = intent.getFloatExtra("watts", 0f)
                        val ts = intent.getLongExtra("ts", System.currentTimeMillis())
                        appendBatterySample(tempC, watts, ts)
                        ToolboxMonitorService.applyRemoteBattery(tempC, watts)
                    }
                    ACTION_MONITOR_STATE -> {
                        ToolboxMonitorService.applyRemoteState(
                            running = intent.getBooleanExtra("running", false),
                            vpnConnected = intent.getBooleanExtra("vpnConnected", false),
                            vpnDnsEnabled = intent.getBooleanExtra("vpnDnsEnabled", false),
                            silentNotifyEnabled = intent.getBooleanExtra("silentNotifyEnabled", true),
                            tempC = intent.getFloatExtra("tempC", 0f),
                            powerW = intent.getFloatExtra("powerW", 0f)
                        )
                    }
                    ACTION_OVERLAY_STATE -> {
                        _overlayRunning.value = intent.getBooleanExtra("running", false)
                        _isRecording.value = intent.getBooleanExtra("recording", false)
                    }
                    ACTION_FPS_SUMMARY -> {
                        val fileName = intent.getStringExtra("fileName") ?: return
                        val summary = FpsRecordSummary(
                            fileName = fileName,
                            sampleCount = intent.getIntExtra("sampleCount", 0),
                            avgFps = intent.getFloatExtra("avgFps", 0f),
                            minFps = intent.getFloatExtra("minFps", 0f),
                            maxFps = intent.getFloatExtra("maxFps", 0f),
                            low1PercentFps = intent.getFloatExtra("low1PercentFps", 0f)
                        )
                        val samples = intent.getFloatArrayExtra("samples")?.toList() ?: emptyList()
                        updateSummary(summary, samples)
                    }
                }
            }
        }
        ContextCompat.registerReceiver(appCtx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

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

    fun updateConfigLocal(context: Context, cfg: OverlayConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("show_fps", cfg.showFps)
            .putBoolean("show_cpu", cfg.showCpu)
            .putBoolean("show_gpu", cfg.showGpu)
            .putBoolean("show_power", cfg.showPower)
            .apply()
        _overlayConfig.value = cfg
    }

    fun updateConfig(context: Context, cfg: OverlayConfig) {
        updateConfigLocal(context, cfg)
        if (_overlayRunning.value) {
            val intent = Intent(context, PerfOverlayService::class.java).apply {
                action = PerfOverlayService.ACTION_UPDATE_CONFIG
                putExtra("show_fps", cfg.showFps)
                putExtra("show_cpu", cfg.showCpu)
                putExtra("show_gpu", cfg.showGpu)
                putExtra("show_power", cfg.showPower)
            }
            context.startService(intent)
        }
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

    @Synchronized
    fun appendBatterySample(tempC: Float, watts: Float, timestampMs: Long = System.currentTimeMillis()) {
        val pList = _powerHistory.value.toMutableList()
        val tList = _tempHistory.value.toMutableList()
        val tsList = _batteryTimestamps.value.toMutableList()
        pList.add(watts)
        tList.add(tempC)
        tsList.add(timestampMs)
        if (pList.size > 180) {
            pList.removeAt(0)
            tList.removeAt(0)
            tsList.removeAt(0)
        }
        _powerHistory.value = pList
        _tempHistory.value = tList
        _batteryTimestamps.value = tsList
    }
}
