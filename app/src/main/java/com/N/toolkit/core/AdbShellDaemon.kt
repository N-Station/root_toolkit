package com.N.toolkit.core

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Base64
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

/**
 * 通过 ADB Shell (UID 2000) 启动的常驻守护进程，用于在不依赖 Shizuku / Root 时
 * 提供完整的 Shell 能力（应用管理、SurfaceFlinger、系统服务等）。
 * 启动方式参考 Shizuku：生成 start.sh 后只需执行单条 adb shell sh <path>/start.sh。
 */
object AdbShellDaemon {
    const val SOCKET_NAME = "roottoolkit_adb_shell"
    private const val SCRIPT_NAME = "start.sh"
    private val pool = Executors.newFixedThreadPool(2)

    fun writeStartScript(context: Context): String {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        val scriptFile = File(dir, SCRIPT_NAME)
        val pkg = context.packageName
        val script = buildString {
            appendLine("#!/system/bin/sh")
            appendLine("PKG=\"$pkg\"")
            appendLine("pm grant \"\$PKG\" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null")
            appendLine("appops set \"\$PKG\" SYSTEM_ALERT_WINDOW allow 2>/dev/null")
            appendLine("appops set \"\$PKG\" GET_USAGE_STATS allow 2>/dev/null")
            appendLine("APK=\"$(pm path \"\$PKG\" | head -n1 | cut -d: -f2)\"")
            appendLine("if [ -n \"\$APK\" ]; then")
            appendLine("  pkill -f \"com.N.toolkit.core.AdbShellDaemon\" 2>/dev/null")
            appendLine("  setsid app_process -Djava.class.path=\"\$APK\" /system/bin com.N.toolkit.core.AdbShellDaemon >/dev/null 2>&1 < /dev/null &")
            appendLine("  echo \"RootToolkit ADB daemon started.\"")
            appendLine("else")
            appendLine("  echo \"APK path not found.\"")
            appendLine("  exit 1")
            appendLine("fi")
        }
        runCatching {
            scriptFile.writeText(script, Charsets.UTF_8)
            scriptFile.setReadable(true, false)
            scriptFile.setExecutable(true, false)
        }
        return "adb shell sh ${scriptFile.absolutePath}"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val server = try {
            LocalServerSocket(SOCKET_NAME)
        } catch (_: Throwable) {
            return
        }
        while (true) {
            val client = try {
                server.accept()
            } catch (_: Throwable) {
                continue
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: LocalSocket) {
        try {
            socket.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
            val line = reader.readLine()?.trim() ?: return
            if (line == "PING") {
                writer.write("PONG\n")
                writer.flush()
                return
            }
            if (line.startsWith("CMD:")) {
                val cmdBytes = Base64.decode(line.removePrefix("CMD:"), Base64.NO_WRAP)
                val cmd = String(cmdBytes, Charsets.UTF_8)
                val (exitCode, out) = runShell(cmd)
                val outB64 = Base64.encodeToString(out.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                writer.write("RES:$exitCode:$outB64\n")
                writer.flush()
            }
        } catch (_: Throwable) {
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun runShell(cmd: String): Pair<Int, String> {
        return try {
            val proc = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trimEnd()
            val code = proc.waitFor()
            code to out
        } catch (e: Throwable) {
            -1 to (e.message ?: "exec failed")
        }
    }
}
