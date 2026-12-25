package com.example.chesslab.chess.analysis.stockfish

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import android.system.Os
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Manages one-time download, atomic installation, verification, permissions, and persistent
 * app-private storage for the Stockfish executable and optional NNUE weights file.
 *
 * Storage location:
 * - Primary: `context.noBackupFilesDir/stockfish/` (persistent app-private internal storage,
 *   never cleared by the OS like `cacheDir`, survives app restarts and background kills, and
 *   excluded from cloud Auto Backup so large binaries do not consume backup quota).
 * - Fallback: `context.filesDir/stockfish/` if `noBackupFilesDir` is unavailable.
 */
class StockfishStorageManager(
    context: Context,
    initialConfig: StockfishDownloadConfig = StockfishDownloadConfig(),
    private val baseDirProvider: () -> File = { resolvePersistentEngineDir(context.applicationContext) },
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    private val httpClientFactory: (StockfishDownloadConfig) -> OkHttpClient = ::defaultHttpClient,
    private val supportedAbisProvider: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
    private val isNetworkAvailableProvider: () -> Boolean = { checkNetworkAvailable(context.applicationContext) },
    private val freeSpaceBytesProvider: (File) -> Long = ::queryAvailableBytes,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    @Volatile
    private var config: StockfishDownloadConfig = initialConfig

    private val mutex = Mutex()

    private val _state = MutableStateFlow<StockfishState>(StockfishState.Idle)
    val state: StateFlow<StockfishState> = _state.asStateFlow()

    companion object {
        const val PREFS_NAME = "stockfish_engine_prefs"
        private const val KEY_ENGINE_PATH = "engine_path"
        private const val KEY_NNUE_PATH = "nnue_path"
        private const val KEY_ENGINE_ABI = "engine_abi"
        private const val KEY_ENGINE_SIZE = "engine_size_bytes"
        private const val KEY_ENGINE_SHA256 = "engine_sha256"
        private const val KEY_CUSTOM_URL_PREFIX = "custom_url_"
        private const val KEY_CUSTOM_NNUE_URL = "custom_nnue_url"

        private const val ENGINE_DIR_NAME = "stockfish"
        private const val ENGINE_FILE_NAME = "stockfish_engine"
        private const val NNUE_FILE_NAME = "stockfish.nnue"
        private const val CHUNK_SIZE = 32 * 1024
        private const val MAX_ARCHIVE_ENTRY_BYTES = 250L * 1024L * 1024L
        private const val MODE_0755 = 0b111_101_101

        private val ELF_MAGIC = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())

        internal fun resolvePersistentEngineDir(context: Context): File {
            val root = context.noBackupFilesDir ?: context.filesDir
            return File(root, ENGINE_DIR_NAME)
        }

        private fun defaultHttpClient(config: StockfishDownloadConfig): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

        private fun checkNetworkAvailable(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching true
                val network = cm.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(true)
        }

        private fun queryAvailableBytes(dir: File): Long {
            return runCatching {
                if (!dir.exists()) dir.mkdirs()
                val stat = StatFs(dir.absolutePath)
                stat.availableBytes
            }.getOrElse { dir.usableSpace }
        }
    }

    /**
     * Updates the download configuration (for example after the user enters a custom binary URL).
     */
    fun updateConfig(newConfig: StockfishDownloadConfig) {
        config = newConfig
    }

    /**
     * Saves a user-configured URL override for the given ABI (or current device ABI) in prefs.
     */
    fun saveCustomBinaryUrl(abi: String, url: String?) {
        val trimmed = url?.trim().orEmpty()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_CUSTOM_URL_PREFIX + abi)
            else putString(KEY_CUSTOM_URL_PREFIX + abi, trimmed)
        }.apply()
    }

    fun getCustomBinaryUrl(abi: String): String? =
        prefs.getString(KEY_CUSTOM_URL_PREFIX + abi, null)?.takeIf { it.isNotBlank() }

    fun saveCustomNnueUrl(url: String?) {
        val trimmed = url?.trim().orEmpty()
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(KEY_CUSTOM_NNUE_URL)
            else putString(KEY_CUSTOM_NNUE_URL, trimmed)
        }.apply()
    }

    fun getCustomNnueUrl(): String? =
        prefs.getString(KEY_CUSTOM_NNUE_URL, null)?.takeIf { it.isNotBlank() }

    /**
     * Resolves the best matching supported ABI for this device (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
     */
    fun resolveDeviceAbi(): String? {
        val abis = supportedAbisProvider()
        return abis.firstOrNull { it in StockfishDownloadConfig.SUPPORTED_ABIS }
    }

    /**
     * Returns the configured URL for [abi], preferring any persisted user override.
     */
    fun resolveBinaryUrl(abi: String): String? {
        return getCustomBinaryUrl(abi) ?: config.binaryUrlsByAbi[abi]?.takeIf { it.isNotBlank() }
    }

    fun resolveNnueUrl(): String? {
        return getCustomNnueUrl() ?: config.nnueUrl?.takeIf { it.isNotBlank() }
    }

    /**
     * Fast local-only check used on app launch to locate an already-installed engine without
     * touching the network. Returns null if missing or invalid.
     */
    fun findInstalledAssets(): StockfishAssets? {
        val storedPath = prefs.getString(KEY_ENGINE_PATH, null)
        val storedAbi = prefs.getString(KEY_ENGINE_ABI, null)
        val storedSha = prefs.getString(KEY_ENGINE_SHA256, null)
        val storedNnuePath = prefs.getString(KEY_NNUE_PATH, null)

        val candidate = if (!storedPath.isNullOrBlank()) {
            File(storedPath)
        } else {
            File(baseDirProvider(), ENGINE_FILE_NAME)
        }

        if (!isValidEngineBinary(candidate, config.minBinaryBytes, storedSha)) {
            return null
        }

        val nnueRequired = resolveNnueUrl() != null
        val nnueFile = storedNnuePath?.let(::File)?.takeIf {
            isValidNnueFile(it, config.minNnueBytes, config.nnueSha256)
        } ?: File(baseDirProvider(), NNUE_FILE_NAME).takeIf {
            isValidNnueFile(it, config.minNnueBytes, config.nnueSha256)
        }
        if (nnueRequired && nnueFile == null) {
            return null
        }

        // Ensure executable bit is intact (cheap local chmod).
        ensureExecutable(candidate)

        val abi = storedAbi ?: resolveDeviceAbi() ?: "unknown"
        return StockfishAssets(
            enginePath = candidate.absolutePath,
            nnuePath = nnueFile?.absolutePath,
            abi = abi,
            sizeBytes = candidate.length()
        )
    }

    /**
     * Idempotent "ensure engine is ready" call. Safe to call repeatedly or concurrently:
     * 1. Checks persistent app-private storage (and prefs path) first; skips network completely
     *    if a valid non-empty engine (and NNUE, if configured) already exists.
     * 2. Otherwise validates device ABI + URL + connectivity + disk space.
     * 3. Atomically downloads to `.tmp`, verifies integrity, extracts archives safely if needed,
     *    renames `.tmp` -> final file, applies `chmod 755`, and persists path in prefs.
     */
    suspend fun ensureEngineReady(forceRedownload: Boolean = false): Result<StockfishAssets> = mutex.withLock {
        withContext(ioDispatcher) {
            _state.value = StockfishState.Checking

            if (!forceRedownload) {
                val existing = findInstalledAssets()
                if (existing != null) {
                    _state.value = StockfishState.Ready(existing)
                    return@withContext Result.success(existing)
                }
            }

            // No valid local install found -> fall back to the one-time download path.
            val deviceAbis = supportedAbisProvider()
            val abi = resolveDeviceAbi()
            if (abi == null) {
                val err = StockfishError.UnsupportedAbi(deviceAbis)
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            val engineUrl = resolveBinaryUrl(abi)
            if (engineUrl.isNullOrBlank()) {
                val err = StockfishError.UrlNotConfigured(abi)
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            if (!isUrlAllowed(engineUrl, config.allowCleartextHttp)) {
                val err = StockfishError.IoFailure("Only HTTPS URLs are allowed for Stockfish downloads.")
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            val nnueUrl = resolveNnueUrl()
            if (nnueUrl != null && !isUrlAllowed(nnueUrl, config.allowCleartextHttp)) {
                val err = StockfishError.IoFailure("Only HTTPS URLs are allowed for NNUE downloads.")
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            val engineDir = baseDirProvider()
            if (!engineDir.exists() && !engineDir.mkdirs()) {
                val err = StockfishError.IoFailure("Could not create persistent directory: ${engineDir.absolutePath}")
                _state.value = StockfishState.Error(err, retryable = true)
                return@withContext Result.failure(StockfishException(err))
            }

            if (!isNetworkAvailableProvider()) {
                val err = StockfishError.NoNetwork()
                _state.value = StockfishState.Error(err, retryable = true)
                return@withContext Result.failure(StockfishException(err))
            }

            val available = freeSpaceBytesProvider(engineDir)
            if (available in 0 until config.requiredFreeMarginBytes) {
                val err = StockfishError.DiskFull(available, config.requiredFreeMarginBytes)
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            val client = httpClientFactory(config)
            val engineDest = File(engineDir, ENGINE_FILE_NAME)
            val nnueDest = File(engineDir, NNUE_FILE_NAME)
            var extractedNnuePath: String? = null

            val engineResult = downloadWithRetry(
                client = client,
                url = engineUrl,
                destFile = engineDest,
                expectedSha256 = config.sha256ByAbi[abi],
                label = "Downloading Stockfish ($abi)…",
                validator = { tmpFile, rawUrl ->
                    if (isArchiveUrl(rawUrl)) {
                        val extracted = extractArchiveSafely(tmpFile, engineDir, nnueDest)
                        extractedNnuePath = extracted.nnueFile?.absolutePath
                        extracted.engineFile
                    } else {
                        tmpFile
                    }
                },
                finalCheck = { file ->
                    isValidEngineBinary(file, config.minBinaryBytes, expectedSha256 = null)
                },
                engineDir = engineDir
            )

            val installedEngine = engineResult.getOrElse { ex ->
                val sfErr = (ex as? StockfishException)?.error ?: StockfishError.IoFailure(ex.message ?: "Download failed", ex)
                _state.value = StockfishState.Error(sfErr, retryable = sfErr !is StockfishError.DiskFull && sfErr !is StockfishError.UnsupportedAbi)
                return@withContext Result.failure(StockfishException(sfErr))
            }

            ensureExecutable(installedEngine)

            var finalNnuePath: String? = extractedNnuePath ?: nnueDest.takeIf {
                isValidNnueFile(it, config.minNnueBytes, config.nnueSha256)
            }?.absolutePath

            if (nnueUrl != null && finalNnuePath == null) {
                val nnueResult = downloadWithRetry(
                    client = client,
                    url = nnueUrl,
                    destFile = nnueDest,
                    expectedSha256 = config.nnueSha256,
                    label = "Downloading NNUE network…",
                    validator = { tmpFile, _ -> tmpFile },
                    finalCheck = { file ->
                        isValidNnueFile(file, config.minNnueBytes, config.nnueSha256)
                    },
                    engineDir = engineDir
                )
                val installedNnue = nnueResult.getOrElse { ex ->
                    val sfErr = (ex as? StockfishException)?.error ?: StockfishError.IoFailure(ex.message ?: "NNUE download failed", ex)
                    _state.value = StockfishState.Error(sfErr, retryable = sfErr !is StockfishError.DiskFull)
                    return@withContext Result.failure(StockfishException(sfErr))
                }
                finalNnuePath = installedNnue.absolutePath
            }

            val finalSha = runCatching { computeSha256(installedEngine) }.getOrNull()
            persistMetadata(
                enginePath = installedEngine.absolutePath,
                nnuePath = finalNnuePath,
                abi = abi,
                sizeBytes = installedEngine.length(),
                sha256 = finalSha
            )

            val assets = StockfishAssets(
                enginePath = installedEngine.absolutePath,
                nnuePath = finalNnuePath,
                abi = abi,
                sizeBytes = installedEngine.length()
            )
            _state.value = StockfishState.Ready(assets)
            Result.success(assets)
        }
    }

    /**
     * Deletes persisted engine files and clears stored metadata (used for explicit repair/reset).
     */
    suspend fun clearInstalledEngine() = mutex.withLock {
        withContext(ioDispatcher) {
            val dir = baseDirProvider()
            runCatching {
                File(dir, ENGINE_FILE_NAME).delete()
                File(dir, "$ENGINE_FILE_NAME.tmp").delete()
                File(dir, NNUE_FILE_NAME).delete()
                File(dir, "$NNUE_FILE_NAME.tmp").delete()
            }
            prefs.edit()
                .remove(KEY_ENGINE_PATH)
                .remove(KEY_NNUE_PATH)
                .remove(KEY_ENGINE_ABI)
                .remove(KEY_ENGINE_SIZE)
                .remove(KEY_ENGINE_SHA256)
                .apply()
            _state.value = StockfishState.Idle
        }
    }

    private fun downloadWithRetry(
        client: OkHttpClient,
        url: String,
        destFile: File,
        expectedSha256: String?,
        label: String,
        validator: (File, String) -> File,
        finalCheck: (File) -> Boolean,
        engineDir: File
    ): Result<File> {
        val attempts = config.maxRetries.coerceAtLeast(0) + 1
        var lastError: StockfishError? = null

        for (attempt in 1..attempts) {
            val tmpFile = File(destFile.parentFile ?: engineDir, "${destFile.name}.tmp")
            safeDelete(tmpFile)

            try {
                _state.value = StockfishState.Downloading(
                    progress = 0f,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    label = if (attempt > 1) "$label (retry $attempt/$attempts)" else label
                )

                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw StockfishException(StockfishError.HttpError(response.code))
                    }
                    val body = response.body ?: throw StockfishException(
                        StockfishError.CorruptFile("Server returned an empty response body.")
                    )
                    val totalBytes = body.contentLength()
                    if (totalBytes > 0) {
                        val freeBytes = freeSpaceBytesProvider(engineDir)
                        val needed = totalBytes + (4L * 1024L * 1024L)
                        if (freeBytes in 0 until needed) {
                            throw StockfishException(StockfishError.DiskFull(freeBytes, needed))
                        }
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L
                    var lastReportMs = 0L
                    FileOutputStream(tmpFile).use { fos ->
                        val buffer = ByteArray(CHUNK_SIZE)
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                fos.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 80L || (totalBytes > 0 && downloaded >= totalBytes)) {
                                    lastReportMs = now
                                    val progress = if (totalBytes > 0) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else null
                                    _state.value = StockfishState.Downloading(progress, downloaded, totalBytes, label)
                                }
                            }
                        }
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }

                    if (downloaded <= 0L || (totalBytes > 0 && downloaded != totalBytes)) {
                        throw StockfishException(
                            StockfishError.CorruptFile("Download incomplete ($downloaded of $totalBytes bytes).")
                        )
                    }

                    if (!expectedSha256.isNullOrBlank()) {
                        val actualHex = digest.digest().toHex()
                        if (!actualHex.equals(expectedSha256.trim(), ignoreCase = true)) {
                            throw StockfishException(
                                StockfishError.CorruptFile("SHA-256 mismatch (expected $expectedSha256, got $actualHex).")
                            )
                        }
                    }
                }

                _state.value = StockfishState.Verifying()
                val readyCandidate = validator(tmpFile, url)

                if (!finalCheck(readyCandidate)) {
                    if (readyCandidate != tmpFile) safeDelete(readyCandidate)
                    throw StockfishException(StockfishError.CorruptFile("File failed binary integrity verification."))
                }

                atomicReplace(readyCandidate, destFile)
                if (readyCandidate != tmpFile) safeDelete(tmpFile)
                return Result.success(destFile)
            } catch (ex: StockfishException) {
                safeDelete(tmpFile)
                lastError = ex.error
                val shouldRetry = ex.error is StockfishError.CorruptFile ||
                    ex.error is StockfishError.Timeout ||
                    (ex.error is StockfishError.HttpError && ex.error.code >= 500)
                if (!shouldRetry || attempt >= attempts) {
                    return Result.failure(ex)
                }
            } catch (ex: SocketTimeoutException) {
                safeDelete(tmpFile)
                lastError = StockfishError.Timeout(cause = ex)
                if (attempt >= attempts) return Result.failure(StockfishException(lastError))
            } catch (ex: UnknownHostException) {
                safeDelete(tmpFile)
                return Result.failure(StockfishException(StockfishError.NoNetwork(cause = ex)))
            } catch (ex: ConnectException) {
                safeDelete(tmpFile)
                return Result.failure(StockfishException(StockfishError.NoNetwork(cause = ex)))
            } catch (ex: IOException) {
                safeDelete(tmpFile)
                val mapped = if (isDiskFullException(ex)) {
                    StockfishError.DiskFull(freeSpaceBytesProvider(engineDir), config.requiredFreeMarginBytes, cause = ex)
                } else {
                    StockfishError.IoFailure(ex.message ?: "I/O error while saving Stockfish.", ex)
                }
                if (mapped is StockfishError.DiskFull || attempt >= attempts) {
                    return Result.failure(StockfishException(mapped))
                }
                lastError = mapped
            }
        }

        return Result.failure(
            StockfishException(lastError ?: StockfishError.IoFailure("Stockfish download failed after $attempts attempts."))
        )
    }

    internal data class ExtractedArchive(val engineFile: File, val nnueFile: File?)

    /**
     * Safely extracts a POSIX `.tar` or `.tar.gz`/`.tgz` archive, defending against path
     * traversal, symlinks, and oversized entries. Picks the largest valid ELF file as the engine
     * and any `.nnue` entry if bundled.
     */
    internal fun extractArchiveSafely(archiveFile: File, targetDir: File, nnueDest: File): ExtractedArchive {
        val tempExtractDir = File(targetDir, "extract_${System.nanoTime()}").apply { mkdirs() }
        try {
            val isGzip = hasGzipMagic(archiveFile)
            val baseStream: InputStream = BufferedInputStream(FileInputStream(archiveFile))
            val tarStream: InputStream = if (isGzip) GZIPInputStream(baseStream) else baseStream

            var bestElf: File? = null
            var bestElfSize = -1L
            var foundNnue: File? = null

            tarStream.use { input ->
                val header = ByteArray(512)
                while (true) {
                    val readHeader = readFullyOrEof(input, header)
                    if (readHeader < 512 || header.all { it == 0.toByte() }) break

                    val name = readTarString(header, 0, 100)
                    val prefix = readTarString(header, 345, 155)
                    val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
                    val size = readTarOctal(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()

                    val isRegularFile = typeFlag == '0' || typeFlag == '\u0000'
                    val paddedSkip = ((size + 511L) / 512L) * 512L

                    if (!isRegularFile || fullName.isBlank()) {
                        skipFully(input, paddedSkip)
                        continue
                    }

                    // Strict archive hygiene: ignore paths containing traversal or absolute roots.
                    if (fullName.startsWith("/") || fullName.contains("..")) {
                        throw StockfishException(
                            StockfishError.ArchiveExtractionFailed("Archive contains unsafe path: $fullName")
                        )
                    }
                    if (size < 0 || size > MAX_ARCHIVE_ENTRY_BYTES) {
                        throw StockfishException(
                            StockfishError.ArchiveExtractionFailed("Archive entry size out of bounds: $fullName")
                        )
                    }

                    val leafName = File(fullName).name
                    val looksLikeNnue = leafName.endsWith(".nnue", ignoreCase = true)
                    val looksLikeCandidate = leafName.contains("stockfish", ignoreCase = true) ||
                        !leafName.contains('.')

                    if (!looksLikeNnue && !looksLikeCandidate) {
                        skipFully(input, paddedSkip)
                        continue
                    }

                    val outFile = File(tempExtractDir, if (looksLikeNnue) "candidate.nnue" else "candidate_${System.nanoTime()}")
                    FileOutputStream(outFile).use { out ->
                        copyLimited(input, out, size)
                        out.flush()
                    }
                    val remainingPadding = paddedSkip - size
                    if (remainingPadding > 0) skipFully(input, remainingPadding)

                    if (looksLikeNnue && outFile.length() >= config.minNnueBytes) {
                        foundNnue = outFile
                    } else if (hasElfMagic(outFile) && outFile.length() > bestElfSize) {
                        bestElf?.delete()
                        bestElf = outFile
                        bestElfSize = outFile.length()
                    } else {
                        outFile.delete()
                    }
                }
            }

            val engineTmp = File(targetDir, "$ENGINE_FILE_NAME.extracted.tmp")
            val elf = bestElf ?: throw StockfishException(
                StockfishError.ArchiveExtractionFailed("No valid Stockfish ELF executable found inside archive.")
            )
            atomicReplace(elf, engineTmp)

            var nnueTmpResult: File? = null
            val nnueCandidate = foundNnue
            if (nnueCandidate != null) {
                atomicReplace(nnueCandidate, nnueDest)
                nnueTmpResult = nnueDest
            }
            return ExtractedArchive(engineTmp, nnueTmpResult)
        } catch (ex: StockfishException) {
            throw ex
        } catch (ex: Exception) {
            throw StockfishException(
                StockfishError.ArchiveExtractionFailed("Failed to extract Stockfish archive: ${ex.message}", ex)
            )
        } finally {
            runCatching { tempExtractDir.deleteRecursively() }
        }
    }

    internal fun isValidEngineBinary(file: File, minBytes: Long, expectedSha256: String?): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len <= 0L || len < minBytes) return false
        if (!hasElfMagic(file)) return false
        if (!expectedSha256.isNullOrBlank()) {
            val actual = runCatching { computeSha256(file) }.getOrNull() ?: return false
            if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) return false
        }
        return true
    }

    internal fun isValidNnueFile(file: File, minBytes: Long, expectedSha256: String?): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len <= 0L || len < minBytes) return false
        if (!expectedSha256.isNullOrBlank()) {
            val actual = runCatching { computeSha256(file) }.getOrNull() ?: return false
            if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) return false
        }
        return true
    }

    internal fun ensureExecutable(file: File): Boolean {
        val osOk = runCatching {
            Os.chmod(file.absolutePath, MODE_0755)
            true
        }.getOrDefault(false)
        val fileOk = runCatching {
            file.setReadable(true, false)
            file.setExecutable(true, false)
        }.getOrDefault(false)
        return osOk || fileOk
    }

    private fun atomicReplace(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        val moved = try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            true
        } catch (_: AtomicMoveNotSupportedException) {
            try {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }

        if (!moved) {
            if (destination.exists()) destination.delete()
            if (!source.renameTo(destination)) {
                throw StockfishException(
                    StockfishError.IoFailure("Failed to atomically move ${source.name} into ${destination.name}.")
                )
            }
        }
    }

    private fun persistMetadata(
        enginePath: String,
        nnuePath: String?,
        abi: String,
        sizeBytes: Long,
        sha256: String?
    ) {
        prefs.edit()
            .putString(KEY_ENGINE_PATH, enginePath)
            .putString(KEY_NNUE_PATH, nnuePath)
            .putString(KEY_ENGINE_ABI, abi)
            .putLong(KEY_ENGINE_SIZE, sizeBytes)
            .putString(KEY_ENGINE_SHA256, sha256)
            .apply()
    }

    private fun isUrlAllowed(url: String, allowCleartext: Boolean): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (scheme == "https") return true
        if (scheme == "http") {
            return allowCleartext || host == "localhost" || host == "127.0.0.1"
        }
        return false
    }

    private fun isArchiveUrl(url: String): Boolean {
        val path = runCatching { URI(url).path?.lowercase().orEmpty() }.getOrElse { url.lowercase() }
        return path.endsWith(".tar.gz") || path.endsWith(".tgz") || path.endsWith(".tar")
    }

    private fun hasElfMagic(file: File): Boolean {
        if (file.length() < 4) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val magic = ByteArray(4)
                input.read(magic) == 4 && magic.contentEquals(ELF_MAGIC)
            }
        }.getOrDefault(false)
    }

    private fun hasGzipMagic(file: File): Boolean {
        if (file.length() < 2) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x1F && b1 == 0x8B
            }
        }.getOrDefault(false)
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(CHUNK_SIZE)
            while (true) {
                val r = input.read(buf)
                if (r == -1) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().toHex()
    }

    private fun isDiskFullException(ex: IOException): Boolean {
        val msg = ex.message?.lowercase().orEmpty()
        return msg.contains("no space left") || msg.contains("enospc") || msg.contains("disk full")
    }

    private fun safeDelete(file: File) {
        runCatching { if (file.exists()) file.delete() }
    }

    private fun readFullyOrEof(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val r = input.read(buf, total, buf.size - total)
            if (r == -1) break
            total += r
        }
        return total
    }

    private fun copyLimited(input: InputStream, out: FileOutputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(CHUNK_SIZE)
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val r = input.read(buf, 0, toRead)
            if (r == -1) throw IOException("Unexpected EOF while extracting archive")
            out.write(buf, 0, r)
            remaining -= r
        }
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(4096)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (r == -1) return
                remaining -= r
            }
        }
    }

    private fun readTarString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = (offset + length).coerceAtMost(header.size)
        while (end < limit && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun readTarOctal(header: ByteArray, offset: Int, length: Int): Long {
        val raw = readTarString(header, offset, length).trim()
        if (raw.isEmpty()) return 0L
        return raw.toLongOrNull(8) ?: 0L
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
