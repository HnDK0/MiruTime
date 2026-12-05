package dev.mirutime.core.log

import java.io.File
import java.io.FileOutputStream

/**
 * Synchronous, line-flushed trace sink for native-crash diagnosis.
 *
 * Unlike [MiruFileLogger], which queues writes on a single background thread,
 * this writer flushes every line before returning. That is the only way the
 * last stage marker survives a SIGSEGV/SIGABRT or a lowmemorykiller SIGKILL,
 * where the process gets no chance to drain a queue. The cost is one small
 * append per traced stage, so callers keep the volume low (stage boundaries,
 * native call enter/exit).
 *
 * The file is rotated at [MAX_BYTES] into `mirutime-trace.log.1`; one previous
 * file is kept. All failures are swallowed: a broken trace must never affect
 * the reader.
 */
object MiruTrace {
    const val TRACE_NAME = "mirutime-trace.log"
    const val MAX_BYTES = 5L * 1024 * 1024

    private val lock = Any()
    private var directory: File? = null
    private var stream: FileOutputStream? = null
    private var written = 0L

    /** Opens (or reopens) the trace file under [dir]. Safe to call repeatedly. */
    fun install(dir: File) {
        synchronized(lock) {
            directory = dir
            runCatching { dir.mkdirs() }
            openLocked(File(dir, TRACE_NAME))
        }
    }

    /** Appends one line and flushes it. No-op until [install]. */
    fun log(line: String) {
        synchronized(lock) {
            val out = stream ?: return
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            if (written + bytes.size > MAX_BYTES) rotateLocked()
            val target = stream ?: return
            runCatching {
                target.write(bytes)
                target.flush()
                written += bytes.size
            }
        }
    }

    fun traceFile(dir: File): File = File(dir, TRACE_NAME)

    /**
     * Last non-blank trace line written by process [pid]. The engine-death toast uses it to name
     * the native stage; filtering by PID keeps the app's own in-process lines out of the report.
     */
    fun lastLineForPid(pid: Int): String? {
        synchronized(lock) {
            val dir = directory ?: return null
            return runCatching {
                val file = File(dir, TRACE_NAME)
                if (!file.isFile || file.length() == 0L) {
                    null
                } else {
                    file.useLines { lines ->
                        lines.lastOrNull { it.isNotBlank() && it.contains(" pid=$pid ") }
                    }
                }
            }.getOrNull()
        }
    }

    private fun openLocked(file: File) {
        runCatching { stream?.close() }
        written = if (file.isFile) file.length() else 0L
        stream = runCatching { FileOutputStream(file, true) }.getOrNull()
    }

    private fun rotateLocked() {
        val dir = directory ?: return
        val file = File(dir, TRACE_NAME)
        runCatching { stream?.close() }
        stream = null
        val previous = File(dir, "$TRACE_NAME.1")
        runCatching { previous.delete() }
        runCatching { file.renameTo(previous) }
        openLocked(file)
    }
}
