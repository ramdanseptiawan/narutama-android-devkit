package id.narutama.devkit.core.runtimetermux.standalone

import android.os.ParcelFileDescriptor
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

internal object NativePty {
    init {
        System.loadLibrary("narutama_pty")
    }

    @JvmStatic
    external fun spawnPty(
        executable: String,
        argv: Array<String>,
        envp: Array<String>,
        cwd: String,
        cols: Int,
        rows: Int
    ): IntArray?

    @JvmStatic
    external fun resizePty(fd: Int, pid: Int, cols: Int, rows: Int): Int

    @JvmStatic
    external fun killProcessGroup(pid: Int, sig: Int): Int

    @JvmStatic
    external fun waitPid(pid: Int, blocking: Boolean): Int

    @JvmStatic
    external fun closeFd(fd: Int): Int
}

internal class PtySessionHost(
    val id: TerminalId,
    val projectId: String,
    val agentId: id.narutama.devkit.core.model.AgentId,
    val title: String,
    private val masterFd: Int,
    val pid: Int,
    initialCols: Int,
    initialRows: Int,
    private val onExited: (Int) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pfd = ParcelFileDescriptor.adoptFd(masterFd)
    private val inputStream = FileInputStream(pfd.fileDescriptor)
    private val outputStream = FileOutputStream(pfd.fileDescriptor)
    private val closed = AtomicBoolean(false)
    private val fdClosed = AtomicBoolean(false)

    private fun closeMasterFdOnce() {
        if (fdClosed.compareAndSet(false, true)) {
            runCatching { inputStream.close() }
            runCatching { outputStream.close() }
            runCatching { pfd.close() }
        }
    }

    @Volatile var cols: Int = initialCols
    @Volatile var rows: Int = initialRows
    @Volatile var exitCode: Int? = null
    @Volatile var isRunning: Boolean = true

    private val replayLock = Any()
    private val replayChunks = ArrayDeque<ByteArray>()
    private var replayBytes = 0
    private val maxReplayBytes = 512 * 1024

    private val liveOutput = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val statusFlow = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    ).apply { tryEmit("CONNECTED") }

    init {
        scope.launch {
            val buf = ByteArray(8192)
            try {
                while (!closed.get()) {
                    val read = inputStream.read(buf)
                    if (read <= 0) break
                    val chunk = buf.copyOf(read)
                    appendReplay(chunk)
                    liveOutput.tryEmit(chunk)
                }
            } catch (_: Exception) {
                // Master FD closed or process exited
            } finally {
                val rc = NativePty.waitPid(pid, true).let { if (it < 0) 0 else it }
                exitCode = rc
                isRunning = false
                closed.set(true)
                closeMasterFdOnce()
                statusFlow.tryEmit("EXITED:$rc")
                onExited(rc)
            }
        }
    }

    private fun appendReplay(chunk: ByteArray) = synchronized(replayLock) {
        replayChunks.addLast(chunk)
        replayBytes += chunk.size
        while (replayBytes > maxReplayBytes && replayChunks.size > 1) {
            replayBytes -= replayChunks.removeFirst().size
        }
    }

    fun attach(): TerminalConnection = object : TerminalConnection {
        override val sessionId: TerminalId = id
        override val outputBytes: Flow<ByteArray> = flow {
            val snapshot = synchronized(replayLock) { replayChunks.toList() }
            snapshot.forEach { emit(it) }
            liveOutput.collect { emit(it) }
        }
        override val statusEvents: Flow<String> = statusFlow

        override suspend fun sendInput(bytes: ByteArray) = withContext(Dispatchers.IO) {
            if (!closed.get() && isRunning) {
                runCatching {
                    synchronized(outputStream) {
                        outputStream.write(bytes)
                        outputStream.flush()
                    }
                }
            }
        }

        override suspend fun resize(cols: Int, rows: Int) = withContext(Dispatchers.IO) {
            val c = cols.coerceIn(20, 300)
            val r = rows.coerceIn(8, 150)
            this@PtySessionHost.cols = c
            this@PtySessionHost.rows = r
            if (!closed.get() && !fdClosed.get() && isRunning) {
                NativePty.resizePty(pfd.fd, pid, c, r)
            }
        }

        override fun close() {
            // Detaching UI does not kill the running PTY process
        }
    }

    fun stop() {
        if (!closed.compareAndSet(false, true)) return
        isRunning = false
        statusFlow.tryEmit("DISCONNECTED")
        NativePty.killProcessGroup(pid, 15) // SIGTERM
        scope.launch {
            try {
                kotlinx.coroutines.delay(300)
                if (NativePty.waitPid(pid, false) < 0) {
                    NativePty.killProcessGroup(pid, 9) // SIGKILL
                }
            } finally {
                closeMasterFdOnce()
                scope.cancel()
            }
        }
    }

    companion object {
        fun spawn(
            id: TerminalId,
            projectId: String,
            agentId: id.narutama.devkit.core.model.AgentId,
            title: String,
            executable: String,
            argv: List<String>,
            env: Map<String, String>,
            cwd: File,
            cols: Int,
            rows: Int,
            onExited: (Int) -> Unit
        ): PtySessionHost {
            val envp = env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
            val pair = NativePty.spawnPty(
                executable = executable,
                argv = argv.toTypedArray(),
                envp = envp,
                cwd = cwd.absolutePath,
                cols = cols,
                rows = rows
            ) ?: error("Failed to spawn PTY for $executable")
            return PtySessionHost(id, projectId, agentId, title, pair[0], pair[1], cols, rows, onExited)
        }
    }
}
