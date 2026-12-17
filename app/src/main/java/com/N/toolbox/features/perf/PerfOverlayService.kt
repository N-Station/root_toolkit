package com.N.toolbox.features.perf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.features.appmanager.AppManagerHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class PerfOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private lateinit var pm: PowerManager
    private var tvOverlay: TextView? = null
    private var loopJob: Job? = null

    private var fpsOnlyMode: Boolean = false
    private val fpsSamples = mutableListOf<Float>()
    private val csvRows = mutableListOf<String>()

    private var lastSfFlips: Long = -1L
    private var lastSfTimeNs: Long = 0L
    private var lastTargetLayer: String? = null
    private var lastLayerPresentNs: Long = 0L

    private var choreoFrames = 0
    private var lastChoreoTimeMs = 0L
    private var choreoActive = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreoActive) return
            choreoFrames++
            Choreographer.getInstance().postFrameCallback(this)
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
        startChoreographerFallback()
        startSamplingLoop()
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
        return START_STICKY
    }

    private fun startChoreographerFallback() {
        choreoActive = true
        lastChoreoTimeMs = SystemClock.elapsedRealtime()
        Choreographer.getInstance().postFrameCallback(frameCallback)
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
            text = "FPS --"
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

    private fun startSamplingLoop() {
        loopJob = scope.launch {
            while (isActive) {
                if (!pm.isInteractive) {
                    delay(3000L)
                    continue
                }
                val cfg = PerfStatsHolder.overlayConfig.value
                val rec = PerfStatsHolder.isRecording.value
                val onlyFps = fpsOnlyMode

                val metrics = withContext(Dispatchers.IO) {
                    val fpsVal = if (onlyFps || cfg.showFps || rec) readRealtimeFps(rec) else 0f
                    val cpuVal = if (!onlyFps && cfg.showCpu) readCpu0Mhz() else 0
                    val gpuVal = if (!onlyFps && cfg.showGpu) ToolboxKit.readGpuFreqMhz() else 0
                    val (tempC, powerW) = if (!onlyFps && cfg.showPower) {
                        ToolboxKit.readBatteryTempAndPower(this@PerfOverlayService)
                    } else {
                        0f to 0f
                    }
                    Sample(fpsVal, cpuVal, gpuVal, tempC, powerW)
                }

                val lines = if (onlyFps) {
                    val prefix = if (rec) "● " else ""
                    listOf("${prefix}FPS ${"%.1f".format(metrics.fps)}")
                } else {
                    buildList {
                        if (cfg.showFps || (!cfg.showCpu && !cfg.showGpu && !cfg.showPower)) {
                            val prefix = if (rec) "● " else ""
                            add("${prefix}FPS ${"%.1f".format(metrics.fps)}")
                        }
                        if (cfg.showCpu) add("CPU ${metrics.cpuMhz}MHz")
                        if (cfg.showGpu) add("GPU ${metrics.gpuMhz}MHz")
                        if (cfg.showPower) add("${"%.2f".format(metrics.powerW)}W")
                    }
                }

                tvOverlay?.apply {
                    text = lines.joinToString("\n")
                    setTextColor(if (rec) Color.parseColor("#FF8A80") else Color.WHITE)
                }

                if (rec) {
                    fpsSamples.add(metrics.fps)
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                    csvRows.add("$ts,${"%.1f".format(metrics.fps)},${metrics.cpuMhz},${metrics.gpuMhz},${metrics.tempC},${metrics.powerW}")
                }

                delay(1000L)
            }
        }
    }

    private suspend fun readRealtimeFps(recordingForeground: Boolean): Float {
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            // 仅在点击录制后抓取前台应用/游戏主渲染图层的实际呈现帧差值（对齐系统开发者选项）
            if (recordingForeground) {
                val fgPkg = ToolboxKit.getForegroundApp()
                if (!fgPkg.isNullOrBlank() && fgPkg != packageName) {
                    val layersRes = PrivilegeManager.exec("dumpsys SurfaceFlinger --list | grep -F '$fgPkg'", log = false)
                    if (layersRes.success && layersRes.output.isNotBlank()) {
                        val candidates = layersRes.output.lines()
                            .map { it.trim() }
                            .filter {
                                it.isNotEmpty() &&
                                    !it.contains("Background for") &&
                                    !it.contains("Bounds for") &&
                                    !it.contains("DimLayer") &&
                                    !it.contains("Splash Screen")
                            }
                        val targetLayer = candidates.firstOrNull { it.contains("SurfaceView") }
                            ?: candidates.firstOrNull { it.contains("BLAST") }
                            ?: candidates.lastOrNull()
                        if (!targetLayer.isNullOrBlank()) {
                            if (targetLayer != lastTargetLayer) {
                                lastTargetLayer = targetLayer
                                lastLayerPresentNs = 0L
                            }
                            val latRes = PrivilegeManager.exec("dumpsys SurfaceFlinger --latency '$targetLayer'", log = false)
                            if (latRes.success && latRes.output.isNotBlank()) {
                                val validTimes = latRes.output.lines().drop(1).mapNotNull { line ->
                                    val cols = line.trim().split(Regex("\\s+"))
                                    if (cols.size >= 2) {
                                        val presentNs = cols[1].toLongOrNull() ?: 0L
                                        if (presentNs > 0L && presentNs != Long.MAX_VALUE) presentNs else null
                                    } else {
                                        null
                                    }
                                }.sorted()
                                if (validTimes.isNotEmpty()) {
                                    val newestNs = validTimes.last()
                                    val prevNs = lastLayerPresentNs
                                    if (prevNs <= 0L) {
                                        lastLayerPresentNs = newestNs
                                    } else {
                                        val newFrames = validTimes.count { it > prevNs }
                                        if (newFrames == 0) {
                                            return 0f
                                        }
                                        val dtSec = (newestNs - prevNs) / 1_000_000_000f
                                        lastLayerPresentNs = newestNs
                                        if (dtSec > 0.05f) {
                                            return newFrames / dtSec
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                lastTargetLayer = null
                lastLayerPresentNs = 0L
            }

            // 未录制时（或切换图层首帧）：使用 SurfaceFlinger 1013 全局帧计数差值
            val sfRes = PrivilegeManager.exec("service call SurfaceFlinger 1013", log = false)
            if (sfRes.success && sfRes.output.contains("Parcel(")) {
                val hexWords = Regex("\\b([0-9a-fA-F]{8})\\b")
                    .findAll(sfRes.output)
                    .map { it.groupValues[1] }
                    .toList()
                val rawHex = if (hexWords.size >= 2 && hexWords[0] == "00000000") hexWords[1] else hexWords.firstOrNull()
                val flips = rawHex?.toLongOrNull(16)
                if (flips != null && flips > 0L) {
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    val prevFlips = lastSfFlips
                    val prevTimeNs = lastSfTimeNs
                    lastSfFlips = flips
                    lastSfTimeNs = nowNs
                    if (prevFlips >= 0L && nowNs > prevTimeNs) {
                        val deltaFlips = (flips - prevFlips).coerceAtLeast(0L)
                        val dtSec = (nowNs - prevTimeNs) / 1_000_000_000f
                        if (dtSec > 0.05f) return (deltaFlips / dtSec).coerceAtLeast(0f)
                    }
                    return 0f
                }
            }
        }

        // 内核实测节点回退
        val drmPaths = listOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps"
        )
        for (p in drmPaths) {
            val raw = ToolboxKit.readSysfs(p) ?: continue
            Regex("([0-9]+\\.?[0-9]*)").find(raw)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                if (it >= 0f) return it
            }
        }

        // Choreographer 帧数差值回退
        val now = SystemClock.elapsedRealtime()
        val dtSec = ((now - lastChoreoTimeMs) / 1000f).coerceAtLeast(0.1f)
        val frames = choreoFrames
        choreoFrames = 0
        lastChoreoTimeMs = now
        return (frames / dtSec).coerceAtLeast(0f)
    }

    private fun toggleRecording() {
        val currentlyRecording = PerfStatsHolder.isRecording.value
        if (!currentlyRecording) {
            fpsSamples.clear()
            csvRows.clear()
            csvRows.add("time,fps,cpu0_mhz,gpu_mhz,temp_c,power_w")
            lastTargetLayer = null
            lastLayerPresentNs = 0L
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
                    "RootToolbox/fps_logs",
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
            PrivilegeManager.appendLog("帧率录制已保存: $fileName (Avg ${"%.1f".format(avg)} FPS)")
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

    private fun readCpu0Mhz(): Int {
        return try {
            val khz = File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").readText().trim().toInt()
            khz / 1000
        } catch (_: Exception) {
            0
        }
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
        choreoActive = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        loopJob?.cancel()
        scope.cancel()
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

    private data class Sample(val fps: Float, val cpuMhz: Int, val gpuMhz: Int, val tempC: Float, val powerW: Float)

    companion object {
        const val EXTRA_FPS_ONLY = "fps_only"
        const val ACTION_TOGGLE_RECORD = "com.N.toolbox.TOGGLE_RECORD"
        const val ACTION_STOP = "com.N.toolbox.STOP_OVERLAY"
        const val ACTION_UPDATE_CONFIG = "com.N.toolbox.UPDATE_OVERLAY_CONFIG"
    }
}
