package jp.linkserver.shutter

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal data class ShutterCommandOutput(val stdout: String, val stderr: String, val exitCode: Int)

/** Drains both pipes while the process runs, with one deadline and bounded memory. */
internal class ShutterCommand(
    private val timeoutMs: Long = 4_000,
    private val maxOutputBytes: Int = 8 * 1024 * 1024,
    private val start: (List<String>) -> Process = { ProcessBuilder(it).start() }
) {
    fun run(args: List<String>): ShutterCommandOutput = collect(start(args), merged = false)

    /** The settings command redirects stderr to stdout before launch. */
    fun runMerged(process: Process): ShutterCommandOutput = collect(process, merged = true)

    private fun collect(process: Process, merged: Boolean): ShutterCommandOutput {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        fun remaining(): Long = (deadline - System.nanoTime()).also {
            check(it > 0) { "Settings dump timed out" }
        }
        fun read(input: InputStream) = FutureTask {
            try { readBounded(input) }
            catch (error: Exception) {
                // A child blocked writing to a failed reader cannot finish by itself.
                runCatching { process.destroyForcibly() }
                throw error
            }
        }.also { Thread(it, "shutter-dump-reader").apply { isDaemon = true }.start() }

        var stdout: FutureTask<String>? = null
        var stderr: FutureTask<String>? = null
        var interrupted = false
        try {
            stdout = read(process.inputStream)
            if (!merged) stderr = read(process.errorStream)
            check(process.waitFor(remaining(), TimeUnit.NANOSECONDS)) { "Settings dump timed out" }
            return ShutterCommandOutput(stdout.get(remaining(), TimeUnit.NANOSECONDS),
                stderr?.get(remaining(), TimeUnit.NANOSECONDS).orEmpty(), process.exitValue())
        } catch (error: InterruptedException) {
            interrupted = true
            throw error
        } finally {
            runCatching { process.destroy() }
            runCatching { if (process.isAlive) process.destroyForcibly() }
            stdout?.cancel(true)
            stderr?.cancel(true)
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.outputStream.close() }
            // Bound cleanup even on interruption, then restore the caller's interrupt flag.
            runCatching { process.waitFor(250, TimeUnit.MILLISECONDS) }
                .onFailure { if (it is InterruptedException) interrupted = true }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun readBounded(input: InputStream): String = input.use {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = it.read(buffer)
            if (count == -1) break
            check(bytes.size() <= maxOutputBytes - count) { "Settings dump exceeded the output limit" }
            bytes.write(buffer, 0, count)
        }
        bytes.toString("UTF-8")
    }
}
