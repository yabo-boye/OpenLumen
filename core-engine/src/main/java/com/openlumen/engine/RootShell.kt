package com.openlumen.engine

import android.util.Log
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Fork: a single root shell kept open for the life of the process.
 *
 * Commands are written to its stdin one at a time, each in a subshell with
 * stdin from /dev/null (so a command cannot eat the next one, and an `exit`
 * inside it ends only the subshell), followed by a marker line that carries
 * the exit code. Output before the marker is the command's output.
 *
 * Returns null when no shell could be used, so the caller can fall back to
 * a one-off `su`. A timeout kills the shell; the next call opens a new one.
 */
internal object RootShell {
    private const val TAG = "OpenLumen/RootShell"
    private const val DEAD_RETRY_MS = 30_000L

    private val lock = Mutex()
    private var proc: Process? = null
    private var writer: OutputStreamWriter? = null
    private var lines: LinkedBlockingQueue<String>? = null
    private val counter = AtomicLong(0)
    @Volatile private var deadUntil = 0L

    suspend fun run(commandLine: String, timeoutMs: Long): Su.SuResult? = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() < deadUntil) return@withContext null
        lock.withLock {
            if (!ensure()) return@withLock null
            val w = writer ?: return@withLock null
            val q = lines ?: return@withLock null
            q.clear()
            val marker = "__OPENLUMEN_" + counter.incrementAndGet() + "__"
            try {
                w.write("( " + commandLine + "\n) </dev/null 2>&1\n")
                w.write("__olrc=$?; echo \"\"; echo \"" + marker + " ${'$'}__olrc\"\n")
                w.flush()
            } catch (e: IOException) {
                Log.d(TAG, "write failed: " + e.message)
                kill()
                return@withLock null
            }
            val out = StringBuilder()
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (true) {
                val left = (deadline - System.nanoTime()) / 1_000_000L
                if (left <= 0) {
                    Log.w(TAG, "timed out after " + timeoutMs + "ms: " + commandLine.take(120))
                    kill()
                    return@withLock Su.SuResult(-1, out.toString().trim(), "")
                }
                val line = try {
                    q.poll(left, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    null
                }
                if (line == null) {
                    if (proc?.isAlive != true) {
                        kill()
                        return@withLock null
                    }
                    continue
                }
                if (line.startsWith(marker)) {
                    val code = line.substringAfter(' ').trim().toIntOrNull() ?: -1
                    return@withLock Su.SuResult(code, out.toString().trim(), "")
                }
                if (out.length < 16 * 1024) out.append(line).append('\n')
            }
            @Suppress("UNREACHABLE_CODE")
            null as Su.SuResult?
        }
    }

    private fun ensure(): Boolean {
        if (proc?.isAlive == true) return true
        kill()
        val p = try {
            ProcessBuilder("su").redirectErrorStream(true).start()
        } catch (e: IOException) {
            Log.d(TAG, "su not on PATH: " + e.message)
            deadUntil = System.currentTimeMillis() + DEAD_RETRY_MS
            return false
        }
        val q = LinkedBlockingQueue<String>()
        Thread({
            try {
                BufferedReader(InputStreamReader(p.inputStream, StandardCharsets.UTF_8)).use { r ->
                    while (true) {
                        val l = r.readLine() ?: break
                        q.offer(l)
                    }
                }
            } catch (_: IOException) {
            }
        }, "OpenLumen-rootshell").apply {
            isDaemon = true
            start()
        }
        proc = p
        lines = q
        writer = OutputStreamWriter(p.outputStream, StandardCharsets.UTF_8)
        return true
    }

    private fun kill() {
        val p = proc
        proc = null
        lines = null
        runCatching { writer?.close() }
        writer = null
        if (p != null) {
            runCatching { p.destroy() }
            if (!p.isAlive) return
            runCatching { p.waitFor(250, TimeUnit.MILLISECONDS) }
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
    }
}
