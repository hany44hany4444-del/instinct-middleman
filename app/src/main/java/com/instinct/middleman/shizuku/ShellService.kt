package com.instinct.middleman.shizuku

import android.content.Context
import java.io.ByteArrayOutputStream

/**
 * The half that runs with the shell (ADB) identity, inside the process Shizuku
 * starts for this app.
 *
 * It only runs the exact commands it is handed. The commands themselves are
 * written in the app's own code ([SecondaryDisplay]), never taken from the
 * channel, so nothing arriving over the relay can turn into an arbitrary shell
 * line.
 */
class ShellService : IShellService.Stub {

    constructor() : super()

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : super()

    override fun execText(cmd: Array<String>): String {
        val result = run(cmd, MAX_TEXT)
        val text = String(result.out, Charsets.UTF_8).trim()
        return if (result.code == 0) text else "exit=${result.code}\n$text"
    }

    override fun execBytes(cmd: Array<String>): ByteArray {
        return run(cmd, MAX_BYTES).out
    }

    override fun destroy() {
        // Shizuku will not kill us on its own.
        System.exit(0)
    }

    private class Done(val code: Int, val out: ByteArray)

    private fun run(cmd: Array<String>, cap: Int): Done {
        val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val buffer = ByteArrayOutputStream()
        process.inputStream.use { input ->
            val chunk = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                if (buffer.size() + read > cap) {
                    buffer.write(chunk, 0, cap - buffer.size())
                    break
                }
                buffer.write(chunk, 0, read)
            }
        }
        val code = runCatching { process.waitFor() }.getOrDefault(-1)
        return Done(code, buffer.toByteArray())
    }

    companion object {
        private const val MAX_TEXT = 256 * 1024
        private const val MAX_BYTES = 8 * 1024 * 1024
    }
}
