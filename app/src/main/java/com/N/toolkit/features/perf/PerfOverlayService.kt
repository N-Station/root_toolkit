package com.N.toolkit.features.perf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.features.appmanager.AppManagerHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class PerfOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private lateinit var pm: PowerManager
    private var tvOverlay: TextView? = null
    private var loopJob: Job? = null

    private var fpsOnlyMode: Boolean = false
    private val fpsSamples = mutableListOf<Float>()
    private val csvRows = mutableListOf<String>()
    private val csvTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    loopJob?.cancel()
                    loopJob = null
                }
                Intent.ACTION_SCREEN_ON -> {
                    startSamplingLoopIfInteractive()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PrivilegeManager.init(this)
        pm = getSystemService(PowerManager::class.java)
        startForeground(2001, buildNotification())
        PerfStatsHolder.loadConfig(this)
        PerfStatsHolder.setOverlayRunning(true)
        broadcastOverlayState()
        setupOverlay()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(screenReceiver, filter)
        startSamplingLoopIfInteractive()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.hasExtra(EXTRA_FPS_ONLY) == true) {
            fpsOnlyMode = intent.getBooleanExtra(EXTRA_FPS_ONLY, false)
        }
        when (intent?.action) {
            ACTION_TOGGLE_RECORD -> toggleRecording()
            ACTION_STOP -> stopSelf()
            ACTION_UPDATE_CONFIG -> {
                val cfg = OverlayConfig(
                    showFps = intent.getBooleanExtra("show_fps", true),
                    showCpu = intent.getBooleanExtra("show_cpu", false),
                    showGpu = intent.getBooleanExtra("show_gpu", false),
                    showPower = intent.getBooleanExtra("show_power", false)
                )
                PerfStatsHolder.updateConfigLocal(this, cfg)
            }
        }
        startSamplingLoopIfInteractive()
        return START_STICKY
    }

    private fun setupOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val bg = GradientDrawable().apply {
            setColor(Color.argb(190, 18, 22, 28))
            cornerRadius = 24f
        }

        val view = TextView(this).apply {
            background = bg
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(20, 10, 20, 10)
            text = "刷新率 --"
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 32
            y = 140
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    wm.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleRecording()
                    true
                }
                else -> false
            }
        }

        tvOverlay = view
        wm.addView(view, params)
    }

    private fun hasShellPrivilege(): Boolean {
        val st = PrivilegeManager.state.value
        return st.mode.level >= PrivilegeMode.SHIZUKU.level || st.adbDaemonAlive
    }

    private fun startSamplingLoopIfInteractive() {
        loopJob?.cancel()
        if (!pm.isInteractive) return
        loopJob = scope.launch {
            while (isActive && pm.isInteractive) {
                val cfg = PerfStatsHolder.overlayConfig.value
                val rec = PerfStatsHolder.isRecording.value
                val onlyFps = fpsOnlyMode

                val metrics = withContext(Dispatchers.IO) {
                    val hz = if (onlyFps || cfg.showFps || rec) readScreenRefreshRate() else 0f
                    val cpuVal = if (!onlyFps && cfg.showCpu) readCpu0Mhz() else 0
                    val gpuVal = if (!onlyFps && cfg.showGpu) ToolboxKit.readGpuFreqMhz() else 0
                    val (tempC, powerW) = if (!onlyFps && cfg.showPower) {
                        ToolboxKit.readBatteryTempAndPower(this@PerfOverlayService)
                    } else {
                        0f to 0f
                    }
                    Sample(hz, cpuVal, gpuVal, tempC, powerW)
                }

                updateOverlayText(metrics, rec)

                if (rec) {
                    fpsSamples.add(metrics.fps)
                    val ts = csvTimeFmt.format(Date())
                    csvRows.add(
                        String.format(
                            Locale.US,
                            "%s,%.1f,%d,%d,%.1f,%.2f",
                            ts, metrics.fps, metrics.cpuMhz, metrics.gpuMhz, metrics.tempC, metrics.powerW
                        )
                    )
                }

                delay(1000L)
            }
        }
    }

    private fun updateOverlayText(metrics: Sample, rec: Boolean) {
        val cfg = PerfStatsHolder.overlayConfig.value
        val onlyFps = fpsOnlyMode
        val fpsText = if (metrics.fps > 0f) "${metrics.fps.roundToInt()}Hz" else "--"
        val lines = if (onlyFps) {
            val prefix = if (rec) "● " else ""
            listOf("${prefix}刷新率 $fpsText")
        } else {
            buildList {
                if (cfg.showFps || (!cfg.showCpu && !cfg.showGpu && !cfg.showPower)) {
                    val prefix = if (rec) "● " else ""
                    add("${prefix}刷新率 $fpsText")
                }
                if (cfg.showCpu) add("CPU ${metrics.cpuMhz}MHz")
                if (cfg.showGpu) add("GPU ${metrics.gpuMhz}MHz")
                if (cfg.showPower) add("${"%.2f".format(metrics.powerW)}W")
            }
        }

        tvOverlay?.apply {
            val newText = lines.joinToString("\n")
            if (text?.toString() != newText) text = newText
            val color = if (rec) Color.parseColor("#FF8A80") else Color.WHITE
            if (currentTextColor != color) setTextColor(color)
        }
    }

    /**
     * 读取屏幕实际刷新率（与开发者选项“显示刷新率”一致），单位 Hz。
     *
     * Display.getRefreshRate() 返回的是应用渲染帧率，静态界面下会被固定为 60；
     * 开发者选项浮窗显示的是 SurfaceFlinger 的物理刷新率（可变刷新率下会降到 1Hz、
     * 滑动时升到 120Hz）。这里优先读取 SurfaceFlinger 的 VRR 统计值，失败时回退到
     * Display API。
     */
    @Suppress("DEPRECATION")
    private suspend fun readScreenRefreshRate(): Float {
        if (hasShellPrivilege()) {
            val res = PrivilegeManager.exec(
                "dumpsys SurfaceFlinger | grep -m1 'Physical Refresh Rate'",
                log = false
            )
            if (res.success) {
                Regex("Physical Refresh Rate\\s*=\\s*([0-9]+(?:\\.[0-9]+)?)")
                    .find(res.output)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toFloatOrNull()
                    ?.let { hz ->
                        if (hz in 1f..1000f) return hz
                    }
            }
        }

        val display = try {
            getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        } catch (_: Exception) {
            null
        }
        val currentRate = try {
            display?.refreshRate ?: 0f
        } catch (_: Exception) {
            0f
        }
        val modeRate = try {
            display?.mode?.refreshRate ?: 0f
        } catch (_: Exception) {
            0f
        }
        return when {
            currentRate in 1f..1000f -> currentRate
            modeRate in 1f..1000f -> modeRate
            else -> 0f
        }
    }

    private fun toggleRecording() {
        val currentlyRecording = PerfStatsHolder.isRecording.value
        if (!currentlyRecording) {
            fpsSamples.clear()
            csvRows.clear()
            csvRows.add("time,refresh_rate_hz,cpu0_mhz,gpu_mhz,temp_c,power_w")
            PerfStatsHolder.setRecording(true)
            broadcastOverlayState()
        } else {
            PerfStatsHolder.setRecording(false)
            broadcastOverlayState()
            saveRecordedFps()
        }
    }

    private fun saveRecordedFps() {
        val samples = fpsSamples.toList()
        val rows = csvRows.toList()
        if (samples.isEmpty()) return

        scope.launch(Dispatchers.IO) {
            val sorted = samples.sorted()
            val avg = samples.average().toFloat()
            val min = sorted.first()
            val max = sorted.last()
            val low1Idx = (sorted.size * 0.01).toInt().coerceIn(0, sorted.lastIndex)
            val low1 = sorted[low1Idx]

            val fileName = "fps_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.csv"
            runCatching {
                AppManagerHelper.saveToDownloads(
                    this@PerfOverlayService,
                    "RootToolkit/fps_logs",
                    fileName,
                    "text/csv"
                ) { out ->
                    out.write(rows.joinToString("\n").toByteArray())
                }
            }.onFailure { e ->
                ToolboxKit.logFeatureError("帧率记录", e.message)
            }

            val summary = FpsRecordSummary(fileName, samples.size, avg, min, max, low1)
            PerfStatsHolder.updateSummary(summary, samples)
            sendBroadcast(
                Intent(PerfStatsHolder.ACTION_FPS_SUMMARY)
                    .setPackage(packageName)
                    .putExtra("fileName", fileName)
                    .putExtra("sampleCount", samples.size)
                    .putExtra("avgFps", avg)
                    .putExtra("minFps", min)
                    .putExtra("maxFps", max)
                    .putExtra("low1PercentFps", low1)
                    .putExtra("samples", samples.toFloatArray())
            )
            PrivilegeManager.appendLog("刷新率记录已保存: $fileName (Avg ${"%.1f".format(avg)} Hz)")
        }
    }

    private fun broadcastOverlayState() {
        sendBroadcast(
            Intent(PerfStatsHolder.ACTION_OVERLAY_STATE)
                .setPackage(packageName)
                .putExtra("running", PerfStatsHolder.overlayRunning.value)
                .putExtra("recording", PerfStatsHolder.isRecording.value)
        )
    }

    private suspend fun readCpu0Mhz(): Int {
        val khz = ToolboxKit.readSysfs("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
            ?.toLongOrNull() ?: return 0
        return (khz / 1000L).toInt()
    }

    private fun buildNotification(): Notification {
        val channelId = "perf_overlay_ch"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "性能浮窗", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(this, channelId)
            .setContentTitle("性能浮窗运行中")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        tvOverlay?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        PerfStatsHolder.setRecording(false)
        PerfStatsHolder.setOverlayRunning(false)
        broadcastOverlayState()
        super.onDestroy()
    }

    private data class Sample(
        val fps: Float,
        val cpuMhz: Int,
        val gpuMhz: Int,
        val tempC: Float,
        val powerW: Float
    )

    companion object {
        const val EXTRA_FPS_ONLY = "fps_only"
        const val ACTION_TOGGLE_RECORD = "com.N.toolkit.TOGGLE_RECORD"
        const val ACTION_STOP = "com.N.toolkit.STOP_OVERLAY"
        const val ACTION_UPDATE_CONFIG = "com.N.toolkit.UPDATE_OVERLAY_CONFIG"
    }
}
