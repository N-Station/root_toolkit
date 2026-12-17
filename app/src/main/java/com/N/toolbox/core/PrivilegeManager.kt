package com.N.toolbox.core

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.provider.Settings
import android.util.Base64
import androidx.core.content.ContextCompat
import com.N.toolbox.IShellService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class PrivilegeMode(val label: String, val level: Int) {
    ROOT("ROOT", 3),
    SHIZUKU("Shizuku", 2),
    ADB("ADB", 1),
    NONE("无权限", 0)
}

data class PrivilegeState(
    val mode: PrivilegeMode = PrivilegeMode.NONE,
    val provider: String = "",
    val detail: String = "未授权，点击前往授权页面",
    val rootAvailable: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val adbGranted: Boolean = false,
    val adbDaemonAlive: Boolean = false
)

data class ShellResult(
    val success: Boolean,
    val output: String,
    val exitCode: Int = if (success) 0 else -1
)

object PrivilegeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val shellMutex = Mutex()
    private var appContextRef: WeakReference<Context>? = null

    private val _state = MutableStateFlow(PrivilegeState())
    val state: StateFlow<PrivilegeState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val logBuffer = CopyOnWriteArrayList<String>()

    private var preferredMode: PrivilegeMode? = null

    private var rootProcess: Process? = null
    private var rootWriter: BufferedWriter? = null
    private var rootReader: BufferedReader? = null

    private var shizukuService: IShellService? = null
    private var shizukuBound = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName("com.N.toolbox", ShellUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(false)
            .version(1)
    }

    private val shizukuConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shizukuService = IShellService.Stub.asInterface(service)
            shizukuBound = true
            scope.launch { refreshPrivilege() }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shizukuService = null
            shizukuBound = false
            scope.launch { refreshPrivilege() }
        }
    }

    fun init(context: Context) {
        appContextRef = WeakReference(context.applicationContext)
        initShizukuListeners()
        if (_state.value.mode == PrivilegeMode.NONE) {
            scope.launch { refreshPrivilege() }
        }
    }

    fun initShizukuListeners() {
        try {
            Shizuku.addBinderReceivedListenerSticky {
                scope.launch { refreshPrivilege() }
            }
            Shizuku.addBinderDeadListener {
                shizukuService = null
                shizukuBound = false
                scope.launch { refreshPrivilege() }
            }
            Shizuku.addRequestPermissionResultListener { _, grantResult ->
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    bindShizukuService()
                    scope.launch { refreshPrivilege() }
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun requestRoot(): Unit {
        preferredMode = PrivilegeMode.ROOT
        scope.launch {
            refreshPrivilege(forceResetRoot = true)
        }
    }

    fun requestShizuku() {
        preferredMode = PrivilegeMode.SHIZUKU
        scope.launch {
            try {
                if (Shizuku.pingBinder()) {
                    if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                        Shizuku.requestPermission(1001)
                    } else {
                        bindShizukuService()
                    }
                }
            } catch (_: Throwable) {
            }
            refreshPrivilege()
        }
    }

    fun requestAdbMode() {
        preferredMode = PrivilegeMode.ADB
        scope.launch {
            refreshPrivilege()
        }
    }

    fun clearPreferredMode() {
        preferredMode = null
        scope.launch {
            refreshPrivilege(forceResetRoot = true)
        }
    }

    private fun bindShizukuService() {
        if (shizukuBound && shizukuService != null) return
        try {
            Shizuku.bindUserService(userServiceArgs, shizukuConn)
        } catch (_: Throwable) {
        }
    }

    private fun isAdbSecureSettingsGranted(): Boolean {
        val ctx = appContextRef?.get() ?: return false
        return ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun refreshPrivilege(forceResetRoot: Boolean = false): PrivilegeState = withContext(Dispatchers.IO) {
        if (forceResetRoot || _state.value.mode != PrivilegeMode.ROOT) {
            closeRootShell()
        }

        // 1. 探测 Root (修复 APatch/KSU/Magisk 共存检测中 which 返回非零导致失败的问题)
        val probeCmd = "id; [ -d /data/adb/ap ] && echo _APATCH_; [ -d /data/adb/ksu ] && echo _KSU_; [ -d /data/adb/magisk ] && echo _MAGISK_; command -v apd ksud magisk 2>/dev/null || true"
        val rootCheck = execRootRaw(probeCmd)
        val rootOk = rootCheck.output.contains("uid=0")
        val rootProvider = when {
            rootCheck.output.contains("_APATCH_") || rootCheck.output.contains("apd") -> "APatch"
            rootCheck.output.contains("_KSU_") || rootCheck.output.contains("ksud") -> "KernelSU"
            rootCheck.output.contains("_MAGISK_") || rootCheck.output.contains("magisk") -> "Magisk"
            rootOk -> "SU"
            else -> ""
        }

        // 2. 探测 Shizuku
        var shizukuOk = false
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                shizukuOk = true
                if (shizukuService == null) {
                    bindShizukuService()
                }
            }
        } catch (_: Throwable) {
        }

        // 3. 探测 ADB 守护进程 & WRITE_SECURE_SETTINGS
        val adbDaemonOk = pingAdbDaemon()
        val adbOk = adbDaemonOk || isAdbSecureSettingsGranted()

        // 4. 优先级仲裁：若用户指定了模式且可用则优先；否则默认 ROOT > SHIZUKU > ADB > NONE
        val chosenMode = when (preferredMode) {
            PrivilegeMode.ROOT -> if (rootOk) PrivilegeMode.ROOT else null
            PrivilegeMode.SHIZUKU -> if (shizukuOk) PrivilegeMode.SHIZUKU else null
            PrivilegeMode.ADB -> if (adbOk) PrivilegeMode.ADB else null
            else -> null
        } ?: when {
            rootOk -> PrivilegeMode.ROOT
            shizukuOk -> PrivilegeMode.SHIZUKU
            adbOk -> PrivilegeMode.ADB
            else -> PrivilegeMode.NONE
        }

        val newState = when (chosenMode) {
            PrivilegeMode.ROOT -> PrivilegeState(
                mode = PrivilegeMode.ROOT,
                provider = rootProvider,
                detail = "已获取完整 Root 权限 ($rootProvider)",
                rootAvailable = rootOk,
                shizukuAvailable = shizukuOk,
                adbGranted = adbOk,
                adbDaemonAlive = adbDaemonOk
            )
            PrivilegeMode.SHIZUKU -> PrivilegeState(
                mode = PrivilegeMode.SHIZUKU,
                provider = "Shizuku",
                detail = if (rootOk) "当前锁定 Shizuku（检测到 Root 可随时切换）" else "已连接 Shizuku Shell (UID 2000)",
                rootAvailable = rootOk,
                shizukuAvailable = shizukuOk,
                adbGranted = adbOk,
                adbDaemonAlive = adbDaemonOk
            )
            PrivilegeMode.ADB -> PrivilegeState(
                mode = PrivilegeMode.ADB,
                provider = if (adbDaemonOk) "ADB Shell" else "SecureSettings",
                detail = if (adbDaemonOk) "已连接 ADB 守护进程 (UID 2000)" else "仅授予 WRITE_SECURE_SETTINGS（建议启动守护进程）",
                rootAvailable = rootOk,
                shizukuAvailable = shizukuOk,
                adbGranted = adbOk,
                adbDaemonAlive = adbDaemonOk
            )
            PrivilegeMode.NONE -> PrivilegeState(
                mode = PrivilegeMode.NONE,
                provider = "",
                detail = "未检测到可用权限，点击进入授权页配置",
                rootAvailable = false,
                shizukuAvailable = false,
                adbGranted = false
            )
        }
        _state.value = newState
        newState
    }

    suspend fun exec(command: String, log: Boolean = true): ShellResult = withContext(Dispatchers.IO) {
        val currentMode = _state.value.mode
        val result = when (currentMode) {
            PrivilegeMode.ROOT -> execRootRaw(command)
            PrivilegeMode.SHIZUKU -> execShizukuRaw(command)
            PrivilegeMode.ADB -> if (_state.value.adbDaemonAlive) execAdbDaemonRaw(command) else execAdbFallback(command)
            PrivilegeMode.NONE -> ShellResult(false, "权限不足：请先在授权页面配置 Root / Shizuku / ADB")
        }
        if (log) {
            appendLog("[${currentMode.name}] $command -> ${if (result.success) "OK" else "FAIL"} (${result.output.take(100)})")
        }
        result
    }


    private fun pingAdbDaemon(): Boolean {
        return try {
            LocalSocket().use { sock ->
                sock.connect(LocalSocketAddress(AdbShellDaemon.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
                sock.soTimeout = 1500
                sock.outputStream.write("PING\n".toByteArray(Charsets.UTF_8))
                sock.outputStream.flush()
                val resp = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8)).readLine()?.trim()
                resp == "PONG"
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun execAdbDaemonRaw(command: String): ShellResult {
        return try {
            LocalSocket().use { sock ->
                sock.connect(LocalSocketAddress(AdbShellDaemon.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
                sock.soTimeout = 20_000
                val b64 = Base64.encodeToString(command.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                sock.outputStream.write("CMD:$b64\n".toByteArray(Charsets.UTF_8))
                sock.outputStream.flush()
                val resp = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8)).readLine()?.trim()
                    ?: return ShellResult(false, "ADB 守护进程无响应")
                if (resp.startsWith("RES:")) {
                    val body = resp.removePrefix("RES:")
                    val sep = body.indexOf(':')
                    if (sep > 0) {
                        val code = body.substring(0, sep).toIntOrNull() ?: -1
                        val outBytes = Base64.decode(body.substring(sep + 1), Base64.NO_WRAP)
                        return ShellResult(code == 0, String(outBytes, Charsets.UTF_8), code)
                    }
                }
                ShellResult(false, resp)
            }
        } catch (e: Throwable) {
            ShellResult(false, e.message ?: "ADB 守护进程连接失败")
        }
    }

    private fun execAdbFallback(command: String): ShellResult {
        val ctx = appContextRef?.get() ?: return ShellResult(false, "Context 未初始化")
        if (!isAdbSecureSettingsGranted()) {
            return ShellResult(false, "未授予 WRITE_SECURE_SETTINGS")
        }
        // 支持以 && 连接的 settings global 命令
        val parts = command.split("&&").map { it.trim() }.filter { it.isNotEmpty() }
        val outputs = mutableListOf<String>()
        for (part in parts) {
            val tokens = part.split(Regex("\\s+"))
            if (tokens.size >= 4 && tokens[0] == "settings" && tokens[2] == "global") {
                val action = tokens[1]
                val key = tokens[3]
                when (action) {
                    "get" -> {
                        val v = Settings.Global.getString(ctx.contentResolver, key) ?: "null"
                        outputs.add(v)
                    }
                    "put" -> {
                        val value = tokens.drop(4).joinToString(" ")
                        val ok = Settings.Global.putString(ctx.contentResolver, key, value)
                        if (!ok) return ShellResult(false, "写入 Global.$key 失败")
                    }
                    "delete" -> {
                        Settings.Global.putString(ctx.contentResolver, key, null)
                    }
                    else -> return ShellResult(false, "ADB 基础模式不支持命令: $part（需 Shizuku 或 Root）")
                }
            } else {
                return ShellResult(false, "当前 ADB 模式仅支持系统设置写入，此操作需 Shizuku 或 Root")
            }
        }
        return ShellResult(true, outputs.joinToString("\n"))
    }

    private suspend fun execRootRaw(command: String): ShellResult = shellMutex.withLock {
        try {
            if (rootProcess == null || rootProcess?.isAlive != true) {
                val p = startSuProcess() ?: return@withLock ShellResult(false, "未找到 su 可执行文件")
                rootProcess = p
                rootWriter = BufferedWriter(OutputStreamWriter(p.outputStream))
                rootReader = BufferedReader(InputStreamReader(p.inputStream))
            }
            val marker = "__END_${UUID.randomUUID()}__"
            val writer = rootWriter ?: return@withLock ShellResult(false, "su stream unavailable")
            val reader = rootReader ?: return@withLock ShellResult(false, "su reader unavailable")

            writer.write("$command\n")
            writer.write("echo ${marker}:$?\n")
            writer.flush()

            val sb = StringBuilder()
            var exitCode = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.startsWith(marker)) {
                    exitCode = line.substringAfter(":").toIntOrNull() ?: 0
                    break
                }
                sb.append(line).append('\n')
            }
            ShellResult(exitCode == 0, sb.toString().trimEnd(), exitCode)
        } catch (e: Exception) {
            closeRootShell()
            ShellResult(false, e.message ?: "su failed")
        }
    }

    private fun startSuProcess(): Process? {
        val candidates = listOf("su", "/system/bin/su", "/debug_ramdisk/su", "/sbin/su")
        for (bin in candidates) {
            try {
                return ProcessBuilder(bin).redirectErrorStream(true).start()
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun execShizukuRaw(command: String): ShellResult {
        val svc = shizukuService ?: return ShellResult(false, "Shizuku 服务未就绪，请在授权页重新绑定")
        return try {
            val out = svc.exec(command)
            if (out.startsWith("ERR:") || out.startsWith("EXIT:")) {
                ShellResult(false, out)
            } else {
                ShellResult(true, out)
            }
        } catch (e: Exception) {
            ShellResult(false, e.message ?: "Shizuku exec failed")
        }
    }

    private fun closeRootShell() {
        try {
            rootWriter?.close()
            rootReader?.close()
            rootProcess?.destroy()
        } catch (_: Throwable) {
        }
        rootProcess = null
        rootWriter = null
        rootReader = null
    }

    fun appendLog(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logBuffer.add(0, "$time | $msg")
        if (logBuffer.size > 150) {
            logBuffer.removeAt(logBuffer.lastIndex)
        }
        _logs.value = logBuffer.toList()
    }

    fun clearLogs() {
        logBuffer.clear()
        _logs.value = emptyList()
    }
}
