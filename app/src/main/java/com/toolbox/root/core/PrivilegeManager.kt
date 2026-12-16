package com.toolbox.root.core

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.toolbox.root.IShellService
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class PrivilegeMode(val label: String) {
    ROOT("ROOT"),
    ADB("ADB (Shizuku)"),
    NONE("无权限")
}

data class PrivilegeState(
    val mode: PrivilegeMode = PrivilegeMode.NONE,
    val provider: String = "",
    val detail: String = "仅基础只读功能可用"
)

data class ShellResult(
    val success: Boolean,
    val output: String,
    val exitCode: Int = if (success) 0 else -1
)

object PrivilegeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val shellMutex = Mutex()

    private val _state = MutableStateFlow(PrivilegeState())
    val state: StateFlow<PrivilegeState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val logBuffer = CopyOnWriteArrayList<String>()

    private var rootProcess: Process? = null
    private var rootWriter: BufferedWriter? = null
    private var rootReader: BufferedReader? = null

    private var shizukuService: IShellService? = null
    private var shizukuBound = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName("com.toolbox.root", ShellUserService::class.java.name))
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
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun requestUpgrade() {
        scope.launch {
            refreshPrivilege()
            if (_state.value.mode == PrivilegeMode.NONE) {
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
            }
        }
    }

    private fun bindShizukuService() {
        if (shizukuBound) return
        try {
            Shizuku.bindUserService(userServiceArgs, shizukuConn)
        } catch (_: Throwable) {
        }
    }

    suspend fun refreshPrivilege(): PrivilegeState = withContext(Dispatchers.IO) {
        val rootCheck = execRootRaw("id; which ksud magisk apd 2>/dev/null")
        if (rootCheck.success && rootCheck.output.contains("uid=0")) {
            val provider = when {
                rootCheck.output.contains("ksud") -> "KernelSU"
                rootCheck.output.contains("apd") -> "APatch"
                rootCheck.output.contains("magisk") -> "Magisk"
                else -> "SU"
            }
            val newState = PrivilegeState(
                mode = PrivilegeMode.ROOT,
                provider = provider,
                detail = "已获取完整 Root 权限 ($provider)"
            )
            _state.value = newState
            return@withContext newState
        }

        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                if (shizukuService == null) {
                    bindShizukuService()
                }
                val newState = PrivilegeState(
                    mode = PrivilegeMode.ADB,
                    provider = "Shizuku",
                    detail = "已连接 ADB Shell (UID 2000)"
                )
                _state.value = newState
                return@withContext newState
            }
        } catch (_: Throwable) {
        }

        val newState = PrivilegeState(
            mode = PrivilegeMode.NONE,
            provider = "",
            detail = "未检测到 Root 或 Shizuku，点击状态栏重试"
        )
        _state.value = newState
        newState
    }

    suspend fun exec(command: String, log: Boolean = true): ShellResult = withContext(Dispatchers.IO) {
        val currentMode = _state.value.mode
        val result = when (currentMode) {
            PrivilegeMode.ROOT -> execRootRaw(command)
            PrivilegeMode.ADB -> execShizukuRaw(command)
            PrivilegeMode.NONE -> ShellResult(false, "权限不足：当前为无权限模式")
        }
        if (log) {
            appendLog("[${currentMode.name}] $command -> ${if (result.success) "OK" else "FAIL"} (${result.output.take(100)})")
        }
        result
    }

    private suspend fun execRootRaw(command: String): ShellResult = shellMutex.withLock {
        try {
            if (rootProcess == null || rootProcess?.isAlive != true) {
                val p = ProcessBuilder("su").redirectErrorStream(true).start()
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

    private fun execShizukuRaw(command: String): ShellResult {
        val svc = shizukuService ?: return ShellResult(false, "Shizuku 服务未就绪，请稍候")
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
}
