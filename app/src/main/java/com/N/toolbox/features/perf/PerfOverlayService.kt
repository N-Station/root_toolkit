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
    private var tvOverlay: TextView? = null
    private var loopJob: Job? = null

    private val fpsSamples = mutableListOf<Float>()
    private val csvRows = mutableListOf<String>()

    private var lastSfFlips: Long = -1L
    private var lastSfTimeMs: Long = 0L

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
        startForeground(2001, buildNotification())
        PerfStatsHolder.loadConfig(this)
        PerfStatsHolder.setOverlayRunning(true)
        setupOverlay()
        startChoreographerFallback()
        startSamplingLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_RECORD -> toggleRecording()
            ACTION_STOP -> stopSelf()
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
                val cfg = PerfStatsHolder.overlayConfig.value
                val rec = PerfStatsHolder.isRecording.value

                val metrics = withContext(Dispatchers.IO) {
                    val fpsVal = if (cfg.showFps || rec) readRealtimeFps() else 0f
                    val cpuVal = if (cfg.showCpu) readCpu0Mhz() else 0
                    val gpuVal = if (cfg.showGpu) ToolboxKit.readGpuFreqMhz() else 0
                    val (tempC, powerW) = ToolboxKit.readBatteryTempAndPower(this@PerfOverlayService)
                    Sample(fpsVal, cpuVal, gpuVal, tempC, powerW)
                }

                val lines = buildList {
                    if (cfg.showFps || (!cfg.showCpu && !cfg.showGpu && !cfg.showPower)) {
                        val prefix = if (rec) "● " else ""
                        add("${prefix}FPS ${"%.1f".format(metrics.fps)}")
                    }
                    if (cfg.showCpu) add("CPU ${metrics.cpuMhz}MHz")
                    if (cfg.showGpu) add("GPU ${metrics.gpuMhz}MHz")
                    if (cfg.showPower) add("${"%.2f".format(metrics.powerW)}W")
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

                delay(1000)
            }
        }
    }

    private suspend fun readRealtimeFps(): Float {
        // 1. 优先通过 SurfaceFlinger 1013 帧计数差值获取真实系统帧率
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            val res = PrivilegeManager.exec("service call SurfaceFlinger 1013", log = false)
            if (res.success) {
                val hexMatch = Regex("Parcel\\(\\s*([0-9a-fA-F]+)(?:\\s+([0-9a-fA-F]+))?").find(res.output)
                val hexVal = hexMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
                    ?: hexMatch?.groupValues?.getOrNull(1)
                val flips = hexVal?.toLongOrNull(16)
                if (flips != null) {
                    val now = SystemClock.elapsedRealtime()
                    val prevFlips = lastSfFlips
                    val prevTime = lastSfTimeMs
                    lastSfFlips = flips
                    lastSfTimeMs = now
                    if (prevFlips >= 0L && now > prevTime) {
                        val deltaFlips = (flips - prevFlips).coerceAtLeast(0L)
                        val dtSec = (now - prevTime) / 1000f
                        return (deltaFlips / dtSec).coerceIn(0f, 240f)
                    }
                    return 0f
                }
            }
        }

        // 2. 尝试读取内核实测节点
        val drmPaths = listOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps"
        )
        for (p in drmPaths) {
            val raw = ToolboxKit.readSysfs(p) ?: continue
            Regex("([0-9]+\\.?[0-9]*)").find(raw)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                if (it > 0f) return it
            }
        }

        // 3. 回退本地 Choreographer 实时帧数差值
        val now = SystemClock.elapsedRealtime()
        val dtSec = ((now - lastChoreoTimeMs) / 1000f).coerceAtLeast(0.1f)
        val frames = choreoFrames
        choreoFrames = 0
        lastChoreoTimeMs = now
        return (frames / dtSec).coerceIn(0f, 240f)
    }

    private fun toggleRecording() {
        val currentlyRecording = PerfStatsHolder.isRecording.value
        if (!currentlyRecording) {
            fpsSamples.clear()
            csvRows.clear()
            csvRows.add("time,fps,cpu0_mhz,gpu_mhz,temp_c,power_w")
            PerfStatsHolder.setRecording(true)
        } else {
            PerfStatsHolder.setRecording(false)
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
            }

            PerfStatsHolder.updateSummary(
                FpsRecordSummary(fileName, samples.size, avg, min, max, low1),
                samples
            )
            PrivilegeManager.appendLog("帧率录制已保存: $fileName (Avg ${"%.1f".format(avg)} FPS)")
        }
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
        super.onDestroy()
    }

    private data class Sample(val fps: Float, val cpuMhz: Int, val gpuMhz: Int, val tempC: Float, val powerW: Float)

    companion object {
        const val ACTION_TOGGLE_RECORD = "com.N.toolbox.TOGGLE_RECORD"
        const val ACTION_STOP = "com.N.toolbox.STOP_OVERLAY"
    }
}
