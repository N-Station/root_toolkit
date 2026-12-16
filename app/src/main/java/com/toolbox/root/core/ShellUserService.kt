package com.toolbox.root.core

import com.toolbox.root.IShellService
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

class ShellUserService : IShellService.Stub() {
    override fun exec(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val out = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                out.append(line).append('\n')
            }
            val code = process.waitFor()
            if (code != 0 && out.isEmpty()) "EXIT:$code" else out.toString().trimEnd()
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
