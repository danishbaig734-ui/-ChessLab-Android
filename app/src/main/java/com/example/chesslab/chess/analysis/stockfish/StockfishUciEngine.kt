package com.example.chesslab.chess.analysis.stockfish

import android.system.Os
import com.example.chesslab.chess.analysis.EngineScore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Abstraction over a launched UCI subprocess so unit tests can substitute a fake engine pipe.
 */
interface EngineProcessHandle {
    val isAlive: Boolean
    fun writeLine(line: String)
    fun readLine(timeoutMs: Long): String?
    fun terminateGracefully(timeoutMs: Long)
    fun destroyForcibly()
}

fun interface EngineProcessLauncher {
    fun launch(executablePath: String, workingDir: File): EngineProcessHandle
}

/**
 * Pure parser for UCI `info` and `bestmove` protocol lines.
 */
object UciParser {
    private val TOKEN_SPLIT = Regex("\\s+")

    fun parseInfo(line: String): UciInfo? {
        if (!line.startsWith("info ")) return null
        val tokens = line.trim().split(TOKEN_SPLIT)
        var i = 1
        var depth = 0
        var selDepth = 0
        var multiPv = 1
        var score: EngineScore? = null
        var isLowerBound = false
        var isUpperBound = false
        var nodes = 0L
        var nps = 0L
        var timeMs = 0L
        val pv = mutableListOf<String>()
        var hasUsefulField = false

        while (i < tokens.size) {
            when (tokens[i]) {
                "depth" -> {
                    depth = tokens.getOrNull(i + 1)?.toIntOrNull() ?: depth
                    hasUsefulField = true
                    i += 2
                }
                "seldepth" -> {
                    selDepth = tokens.getOrNull(i + 1)?.toIntOrNull() ?: selDepth
                    i += 2
                }
                "multipv" -> {
                    multiPv = tokens.getOrNull(i + 1)?.toIntOrNull()?.coerceAtLeast(1) ?: multiPv
                    i += 2
                }
                "score" -> {
                    val kind = tokens.getOrNull(i + 1)
                    val value = tokens.getOrNull(i + 2)?.toIntOrNull()
                    if (kind == "cp" && value != null) {
                        score = EngineScore.Centipawns(value)
                        hasUsefulField = true
                    } else if (kind == "mate" && value != null) {
                        score = EngineScore.MateIn(value)
                        hasUsefulField = true
                    }
                    i += 3
                    while (i < tokens.size && (tokens[i] == "lowerbound" || tokens[i] == "upperbound")) {
                        if (tokens[i] == "lowerbound") isLowerBound = true
                        if (tokens[i] == "upperbound") isUpperBound = true
                        i++
                    }
                }
                "nodes" -> {
                    nodes = tokens.getOrNull(i + 1)?.toLongOrNull() ?: nodes
                    i += 2
                }
                "nps" -> {
                    nps = tokens.getOrNull(i + 1)?.toLongOrNull() ?: nps
                    i += 2
                }
                "time" -> {
                    timeMs = tokens.getOrNull(i + 1)?.toLongOrNull() ?: timeMs
                    i += 2
                }
                "pv" -> {
                    hasUsefulField = true
                    i++
                    while (i < tokens.size) {
                        pv.add(tokens[i])
                        i++
                    }
                }
                "string" -> return null // Informational log line, not an evaluation update.
                else -> i++
            }
        }

        if (!hasUsefulField) return null
        return UciInfo(
            depth = depth,
            selDepth = selDepth,
            multiPv = multiPv,
            score = score,
            isLowerBound = isLowerBound,
            isUpperBound = isUpperBound,
            nodes = nodes,
            nps = nps,
            timeMs = timeMs,
            pv = pv
        )
    }

    /**
     * Parses `bestmove <uci> [ponder <uci>]`. Returns `(bestMove, ponderMove)` or null.
     */
    fun parseBestMove(line: String): Pair<String?, String?>? {
        if (!line.startsWith("bestmove")) return null
        val tokens = line.trim().split(TOKEN_SPLIT)
        val rawBest = tokens.getOrNull(1)
        val best = rawBest?.takeUnless { it == "(none)" || it == "0000" }
        val ponderIdx = tokens.indexOf("ponder")
        val ponder = if (ponderIdx >= 0) {
            tokens.getOrNull(ponderIdx + 1)?.takeUnless { it == "(none)" || it == "0000" }
        } else null
        return best to ponder
    }
}

/**
 * Default ProcessBuilder-based UCI subprocess implementation.
 * Applies `chmod 755` before launch, merges stderr into stdout to avoid pipe deadlocks,
 * and reads lines on a dedicated daemon thread into a bounded queue for timeout-safe reads.
 */
class ProcessBuilderEngineLauncher : EngineProcessLauncher {

    companion object {
        private const val MODE_0755 = 0b111_101_101
        private val EOF_SENTINEL = Any()
    }

    override fun launch(executablePath: String, workingDir: File): EngineProcessHandle {
        val file = File(executablePath)
        if (!file.exists() || !file.isFile) {
            throw StockfishException(StockfishError.BinaryNotBundled("Stockfish binary not bundled"))
        }

        if (!file.canExecute()) {
            runCatching { Os.chmod(file.absolutePath, MODE_0755) }
            runCatching {
                file.setReadable(true, false)
                file.setExecutable(true, false)
            }
        }

        val process = try {
            ProcessBuilder(file.absolutePath)
                .directory(workingDir)
                .redirectErrorStream(true)
                .start()
        } catch (ex: IOException) {
            val msg = ex.message.orEmpty()
            if (msg.contains("Permission denied", ignoreCase = true) ||
                msg.contains("error=13", ignoreCase = true) ||
                msg.contains("EACCES", ignoreCase = true)
            ) {
                throw StockfishException(
                    StockfishError.ExecutionBlocked(
                        "Android blocked running Stockfish from ${file.parentFile?.absolutePath ?: "nativeLibraryDir"} ($msg).",
                        ex
                    )
                )
            }
            throw StockfishException(StockfishError.IoFailure("Failed to start Stockfish process: $msg", ex))
        } catch (ex: SecurityException) {
            throw StockfishException(
                StockfishError.ExecutionBlocked("OS security policy denied launching Stockfish.", ex)
            )
        }

        return StandardProcessHandle(process)
    }

    private class StandardProcessHandle(private val process: Process) : EngineProcessHandle {
        private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        private val lineQueue = LinkedBlockingQueue<Any>()

        private val readerThread = Thread(
            {
                try {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            lineQueue.offer(line)
                        }
                    }
                } catch (_: IOException) {
                    // Process closed or destroyed; sentinel unblocks readers.
                } finally {
                    lineQueue.offer(EOF_SENTINEL)
                }
            },
            "StockfishStdoutReader"
        ).apply {
            isDaemon = true
            start()
        }

        override val isAlive: Boolean
            get() = process.isAlive

        override fun writeLine(line: String) {
            try {
                writer.write(line)
                writer.newLine()
                writer.flush()
            } catch (ex: IOException) {
                throw StockfishException(StockfishError.ProcessDied("Failed to write to Stockfish stdin.", ex))
            }
        }

        override fun readLine(timeoutMs: Long): String? {
            val item = try {
                lineQueue.poll(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            } ?: return null
            return if (item === EOF_SENTINEL) null else item as String
        }

        override fun terminateGracefully(timeoutMs: Long) {
            runCatching { writer.close() }
            val exited = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                destroyForcibly()
            }
            runCatching { readerThread.join(200L) }
        }

        override fun destroyForcibly() {
            runCatching { process.destroyForcibly() }
            runCatching { writer.close() }
        }
    }
}

/**
 * Thread-safe UCI protocol wrapper for Stockfish supporting `start`, `send`, `read`, `configure`,
 * `analyzePosition`, `stop`, and `quit`.
 */
class StockfishUciEngine(
    private val launcher: EngineProcessLauncher = ProcessBuilderEngineLauncher(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val commandMutex = Mutex()

    @Volatile
    private var handle: EngineProcessHandle? = null

    @Volatile
    private var activeEnginePath: String? = null

    @Volatile
    private var lastAppliedConfig: StockfishEngineConfig? = null

    @Volatile
    private var searchStopRequested: Boolean = false

    companion object {
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 10_000L
        const val DEFAULT_READY_TIMEOUT_MS = 8_000L
        const val DEFAULT_SEARCH_TIMEOUT_MS = 25_000L
    }

    val isRunning: Boolean
        get() = handle?.isAlive == true

    /**
     * Launches Stockfish and performs the `uci` -> `uciok` and `isready` -> `readyok` handshake.
     * Safe to call repeatedly: if the same binary is already running, reuses the live process.
     */
    suspend fun start(
        enginePath: String,
        nnuePath: String? = null,
        config: StockfishEngineConfig = StockfishEngineConfig(),
        handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS
    ): Result<Unit> = commandMutex.withLock {
        withContext(ioDispatcher) {
            val current = handle
            if (current != null && current.isAlive && activeEnginePath == enginePath) {
                return@withContext Result.success(Unit)
            }

            // Tear down any dead or stale handle before relaunching.
            destroyInternal()

            val file = File(enginePath)
            val workingDir = file.parentFile ?: File(".")
            val proc = try {
                launcher.launch(enginePath, workingDir)
            } catch (ex: StockfishException) {
                return@withContext Result.failure(ex)
            } catch (ex: Exception) {
                return@withContext Result.failure(
                    StockfishException(StockfishError.IoFailure("Could not launch Stockfish: ${ex.message}", ex))
                )
            }

            handle = proc
            activeEnginePath = enginePath
            lastAppliedConfig = null

            try {
                sendLocked("uci")
                val uciOk = waitForLineLocked("uciok", handshakeTimeoutMs)
                if (!uciOk) {
                    throw StockfishException(
                        StockfishError.ProcessDied("Stockfish did not respond with 'uciok' in time.")
                    )
                }

                if (!nnuePath.isNullOrBlank() && File(nnuePath).isFile) {
                    sendLocked("setoption name EvalFile value $nnuePath")
                }

                applyConfigLocked(config)
                sendLocked("isready")
                val readyOk = waitForLineLocked("readyok", DEFAULT_READY_TIMEOUT_MS)
                if (!readyOk) {
                    throw StockfishException(
                        StockfishError.ProcessDied("Stockfish did not respond with 'readyok' in time.")
                    )
                }
                Result.success(Unit)
            } catch (ex: StockfishException) {
                destroyInternal()
                Result.failure(ex)
            } catch (ex: Exception) {
                destroyInternal()
                Result.failure(StockfishException(StockfishError.ProcessDied(ex.message ?: "UCI handshake failed", ex)))
            }
        }
    }

    /**
     * Sends a raw UCI command line to the running engine.
     */
    suspend fun send(command: String): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            sendLocked(command)
        }
    }

    /**
     * Reads one line from Stockfish stdout up to [timeoutMs].
     */
    suspend fun read(timeoutMs: Long = 1_000L): String? = withContext(ioDispatcher) {
        val proc = handle ?: return@withContext null
        proc.readLine(timeoutMs)
    }

    /**
     * Applies skill level, threads, hash size, and MultiPV options over UCI.
     */
    suspend fun configure(config: StockfishEngineConfig): Result<Unit> = commandMutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                ensureAliveLocked()
                applyConfigLocked(config)
                sendLocked("isready")
                if (!waitForLineLocked("readyok", DEFAULT_READY_TIMEOUT_MS)) {
                    throw StockfishException(StockfishError.ProcessDied("Engine unresponsive after updating options."))
                }
            }
        }
    }

    /**
     * Runs `position fen <fen>` + `go` (using [StockfishEngineConfig.moveTimeMs] or
     * [StockfishEngineConfig.depth]), streaming parsed [UciInfo] lines via [onInfo] until
     * `bestmove` arrives or [stop] is called.
     */
    suspend fun analyzePosition(
        fen: String,
        config: StockfishEngineConfig,
        searchTimeoutMs: Long = DEFAULT_SEARCH_TIMEOUT_MS,
        onInfo: (UciInfo) -> Unit = {}
    ): Result<UciResult> = commandMutex.withLock {
        withContext<Result<UciResult>>(ioDispatcher) {
            try {
                ensureAliveLocked()
                if (lastAppliedConfig != config) {
                    applyConfigLocked(config)
                }

                searchStopRequested = false
                sendLocked("isready")
                if (!waitForLineLocked("readyok", DEFAULT_READY_TIMEOUT_MS)) {
                    throw StockfishException(StockfishError.ProcessDied("Stockfish stopped responding before analysis."))
                }

                sendLocked("position fen $fen")
                val goCmd = buildGoCommand(config)
                sendLocked(goCmd)

                val infosByMultiPv = LinkedHashMap<Int, UciInfo>()
                var maxDepth = 0
                var maxNodes = 0L
                val deadline = System.currentTimeMillis() + searchTimeoutMs

                var finalResult: UciResult? = null
                while (finalResult == null) {
                    if (searchStopRequested) {
                        runCatching { sendLocked("stop") }
                        searchStopRequested = false
                    }
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        runCatching { sendLocked("stop") }
                        // Give Stockfish a brief window to flush bestmove.
                        val flushed = waitForBestMove(1_500L, infosByMultiPv, onInfo)
                        finalResult = UciResult(
                            bestMove = flushed?.first,
                            ponderMove = flushed?.second,
                            infosByMultiPv = infosByMultiPv.toMap(),
                            maxDepth = maxDepth,
                            nodes = maxNodes
                        )
                        break
                    }

                    val proc = handle ?: throw StockfishException(StockfishError.ProcessDied())
                    val line = proc.readLine(remaining.coerceAtMost(500L))
                    if (line == null) {
                        if (!proc.isAlive) {
                            throw StockfishException(StockfishError.ProcessDied())
                        }
                        continue
                    }

                    if (line.startsWith("info ")) {
                        val parsed = UciParser.parseInfo(line)
                        if (parsed != null) {
                            mergeUciInfo(infosByMultiPv[parsed.multiPv], parsed)?.let { merged ->
                                infosByMultiPv[parsed.multiPv] = merged
                            }
                            if (parsed.depth > maxDepth) maxDepth = parsed.depth
                            if (parsed.nodes > maxNodes) maxNodes = parsed.nodes
                            onInfo(parsed)
                        }
                    } else if (line.startsWith("bestmove")) {
                        val bm = UciParser.parseBestMove(line)
                        finalResult = UciResult(
                            bestMove = bm?.first,
                            ponderMove = bm?.second,
                            infosByMultiPv = infosByMultiPv.toMap(),
                            maxDepth = maxDepth,
                            nodes = maxNodes
                        )
                    }
                }
                Result.success(
                    finalResult ?: UciResult(
                        bestMove = null,
                        ponderMove = null,
                        infosByMultiPv = infosByMultiPv.toMap(),
                        maxDepth = maxDepth,
                        nodes = maxNodes
                    )
                )
            } catch (ex: StockfishException) {
                if (ex.error is StockfishError.ProcessDied) {
                    destroyInternal()
                }
                Result.failure(ex)
            } catch (ex: Exception) {
                Result.failure(StockfishException(StockfishError.IoFailure(ex.message ?: "UCI analysis failed", ex)))
            }
        }
    }

    /**
     * Signals an active search to stop early (safe to call from any thread without waiting on mutex).
     */
    fun stop() {
        searchStopRequested = true
        val proc = handle
        if (proc != null && proc.isAlive) {
            runCatching { proc.writeLine("stop") }
        }
    }

    /**
     * Gracefully sends `quit` and terminates the subprocess if it does not exit promptly.
     */
    suspend fun quit() = commandMutex.withLock {
        withContext(ioDispatcher) {
            val proc = handle ?: return@withContext
            searchStopRequested = true
            runCatching {
                if (proc.isAlive) {
                    proc.writeLine("stop")
                    proc.writeLine("quit")
                }
            }
            proc.terminateGracefully(1_000L)
            handle = null
            activeEnginePath = null
            lastAppliedConfig = null
        }
    }

    private fun buildGoCommand(config: StockfishEngineConfig): String {
        val mt = config.clampedMoveTimeMs
        return if (mt != null) {
            "go movetime $mt"
        } else {
            "go depth ${config.clampedDepth}"
        }
    }

    private fun applyConfigLocked(config: StockfishEngineConfig) {
        sendLocked("setoption name Threads value ${config.clampedThreads}")
        sendLocked("setoption name Hash value ${config.clampedHashMb}")
        sendLocked("setoption name MultiPV value ${config.clampedMultiPv}")
        sendLocked("setoption name Skill Level value ${config.clampedSkillLevel}")
        lastAppliedConfig = config
    }

    private fun ensureAliveLocked() {
        val proc = handle
        if (proc == null || !proc.isAlive) {
            throw StockfishException(StockfishError.ProcessDied("Stockfish engine is not running."))
        }
    }

    private fun sendLocked(command: String) {
        val proc = handle ?: throw StockfishException(StockfishError.InvalidState("Stockfish is not started."))
        if (!proc.isAlive) {
            throw StockfishException(StockfishError.ProcessDied("Stockfish process is no longer alive."))
        }
        proc.writeLine(command)
    }

    private fun waitForLineLocked(expectedToken: String, timeoutMs: Long): Boolean {
        val proc = handle ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtMost(250L)
            val line = proc.readLine(remaining.coerceAtLeast(1L))
            if (line == null) {
                if (!proc.isAlive) return false
                continue
            }
            if (line.trim() == expectedToken) return true
        }
        return false
    }

    private fun waitForBestMove(
        timeoutMs: Long,
        infosByMultiPv: MutableMap<Int, UciInfo>,
        onInfo: (UciInfo) -> Unit
    ): Pair<String?, String?>? {
        val proc = handle ?: return null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val line = proc.readLine(200L) ?: continue
            if (line.startsWith("info ")) {
                val parsed = UciParser.parseInfo(line)
                if (parsed != null) {
                    mergeUciInfo(infosByMultiPv[parsed.multiPv], parsed)?.let { merged ->
                        infosByMultiPv[parsed.multiPv] = merged
                    }
                    onInfo(parsed)
                }
            } else if (line.startsWith("bestmove")) {
                return UciParser.parseBestMove(line)
            }
        }
        return null
    }

    private fun mergeUciInfo(existing: UciInfo?, incoming: UciInfo): UciInfo? {
        // Ignore score-less progress lines (e.g. `info depth 12 currmove e2e4`, `info depth 12 nodes ...`)
        // when they would clobber an already-known scored PV line.
        if (incoming.score == null) {
            return existing
        }
        val existingExact = existing != null &&
            existing.score != null &&
            !existing.isLowerBound &&
            !existing.isUpperBound
        val incomingBound = incoming.isLowerBound || incoming.isUpperBound
        if (existingExact && incomingBound && existing.depth == incoming.depth) {
            return existing
        }
        return incoming
    }

    private fun destroyInternal() {
        searchStopRequested = true
        handle?.destroyForcibly()
        handle = null
        activeEnginePath = null
        lastAppliedConfig = null
    }
}
