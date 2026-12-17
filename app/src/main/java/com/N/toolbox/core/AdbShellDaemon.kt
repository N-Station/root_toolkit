package com.N.toolbox.core

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Base64
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

/**
 * 通过 ADB Shell (UID 2000) 启动的常驻守护进程，用于在不依赖 Shizuku / Root 时
 * 提供完整的 Shell 能力（应用管理、SurfaceFlinger、系统服务等）。
 */
object AdbShellDaemon {
    const val SOCKET_NAME = "roottoolbox_adb_shell"
    private val pool = Executors.newCachedThreadPool()

    @JvmStatic
    fun main(args: Array<String>) {
        val server = try {
            LocalServerSocket(SOCKET_NAME)
        } catch (_: Throwable) {
            // 已有实例监听时直接退出，避免重复进程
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
