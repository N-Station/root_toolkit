package com.toolbox.root.features.perf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.PrivilegeMode
import com.toolbox.root.features.appmanager.AppManagerHelper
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
    private var rootView: LinearLayout? = null
    private lateinit var tvMetrics: TextView
    private lateinit var tvRecordBtn: TextView
    private var loopJob: Job? = null

    private val fpsSamples = mutableListOf<Float>()
    private val csvRows = mutableListOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(2001, buildNotification())
        PerfStatsHolder.setOverlayRunning(true)
        setupOverlay()
        startSamplingLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_RECORD -> toggleRecording()
            ACTION_STOP -> stopSelf()
        }
        return START_STICKY
    }

    private fun setupOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(200, 18, 22, 28))
            setPadding(24, 16, 24, 16)
        }

        tvMetrics = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            text = "FPS: --\nCPU: -- MHz\n温度: --℃ | 功耗: --W"
        }

        tvRecordBtn = TextView(this).apply {
            setTextColor(Color.parseColor("#64B5F6"))
            textSize = 11f
            setPadding(0, 8, 0, 0)
            text = "[● 开始录制帧率]"
            setOnClickListener { toggleRecording() }
        }

        container.addView(tvMetrics)
        container.addView(tvRecordBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    wm.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        rootView = container
        wm.addView(container, params)
    }

    private fun startSamplingLoop() {
        loopJob = scope.launch {
            while (isActive) {
                val (fps, cpuMhz, tempC, powerW) = withContext(Dispatchers.IO) {
                    val fpsVal = readCurrentFps()
                    val cpuVal = readCpu0Mhz()
                    val (t, w) = readBatteryMetrics()
                    Quad(fpsVal, cpuVal, t, w)
                }

                tvMetrics.text = String.format(
                    Locale.US,
                    "FPS: %.1f\nCPU0: %d MHz\n电池: %.1f℃ | %.2f W",
                    fps, cpuMhz, tempC, powerW
                )

                if (PerfStatsHolder.isRecording.value && fps > 0f) {
                    fpsSamples.add(fps)
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                    csvRows.add("$ts,$fps,$cpuMhz,$tempC,$powerW")
                }

                delay(1000)
            }
        }
    }

    private fun toggleRecording() {
        val currentlyRecording = PerfStatsHolder.isRecording.value
        if (!currentlyRecording) {
            fpsSamples.clear()
            csvRows.clear()
            csvRows.add("time,fps,cpu0_mhz,temp_c,power_w")
            PerfStatsHolder.setRecording(true)
            tvRecordBtn.text = "[■ 停止并保存帧率]"
            tvRecordBtn.setTextColor(Color.parseColor("#EF5350"))
        } else {
            PerfStatsHolder.setRecording(false)
            tvRecordBtn.text = "[● 开始录制帧率]"
            tvRecordBtn.setTextColor(Color.parseColor("#64B5F6"))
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
                FpsRecordSummary(fileName, samples.size, avg, min, max, low1)
            )
            PrivilegeManager.appendLog("帧率录制已保存: $fileName (Avg ${"%.1f".format(avg)} FPS)")
        }
    }

    private suspend fun readCurrentFps(): Float {
        // 1. 尝试直接读取内核 DRM FPS 节点 (Root/部分设备可直接读取)
        val drmPaths = listOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps"
        )
        for (p in drmPaths) {
            try {
                val f = File(p)
                if (f.canRead()) {
                    val raw = f.readText()
                    Regex("([0-9]+\\.?[0-9]*)").find(raw)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                        if (it > 0f) return it
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 2. 通过 Root / Shizuku 读取 SurfaceFlinger 或系统刷新率
        if (PrivilegeManager.state.value.mode != PrivilegeMode.NONE) {
            val res = PrivilegeManager.exec("cat /sys/class/drm/sde-crtc-0/measured_fps 2>/dev/null || dumpsys display | grep -m1 'mActiveSfDisplayMode' || true", log = false)
            Regex("fps[=:\\s]+([0-9]+\\.?[0-9]*)").find(res.output)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                if (it > 0f) return it
            }
        }

        // 3. 兜底使用当前屏幕刷新率
        return try {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.refreshRate
        } catch (_: Exception) {
            60f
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

    private fun readBatteryMetrics(): Pair<Float, Float> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3800) ?: 3800
        val watts = abs(ua / 1_000_000f) * (mv / 1000f)
        return temp to watts
    }

    private fun buildNotification(): Notification {
        val channelId = "perf_overlay_ch"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "性能浮窗监控", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(this, channelId)
            .setContentTitle("性能面板运行中")
            .setContentText("正在实时监测 FPS、温度与功耗")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        rootView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        PerfStatsHolder.setRecording(false)
        PerfStatsHolder.setOverlayRunning(false)
        super.onDestroy()
    }

    private data class Quad(val fps: Float, val cpuMhz: Int, val tempC: Float, val powerW: Float)

    companion object {
        const val ACTION_TOGGLE_RECORD = "com.toolbox.root.TOGGLE_RECORD"
        const val ACTION_STOP = "com.toolbox.root.STOP_OVERLAY"
    }
}
