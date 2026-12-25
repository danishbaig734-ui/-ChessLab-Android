package com.example.chesslab.chess.analysis.stockfish

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Resolves the bundled Stockfish native binary from `applicationInfo.nativeLibraryDir/libstockfish.so`.
 *
 * Stockfish is packaged inside `app/src/main/jniLibs/<abi>/libstockfish.so` with
 * `useLegacyPackaging = true`, so Android extracts it at install time to `nativeLibraryDir`
 * with executable permissions, complying with Android 10+ W^X (`noexec` on app data directories).
 */
class StockfishStorageManager(
    context: Context,
    private val nativeLibDirProvider: () -> String? = { context.applicationContext.applicationInfo.nativeLibraryDir },
    private val supportedAbisProvider: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    private val mutex = Mutex()

    private val _state = MutableStateFlow<StockfishState>(StockfishState.Idle)
    val state: StateFlow<StockfishState> = _state.asStateFlow()

    companion object {
        const val BUNDLED_BINARY_NAME = "libstockfish.so"
        val BUNDLED_ABIS: List<String> = listOf("arm64-v8a")
        private val ELF_MAGIC = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
    }

    /**
     * Returns the primary device ABI supported by the app, or the first reported ABI.
     */
    fun resolveDeviceAbi(): String? {
        val abis = supportedAbisProvider()
        return abis.firstOrNull { it in BUNDLED_ABIS } ?: abis.firstOrNull()
    }

    /**
     * Resolves the bundled Stockfish executable inside `applicationInfo.nativeLibraryDir`.
     */
    fun resolveBundledBinaryFile(): File? {
        val libDir = nativeLibDirProvider()?.takeIf { it.isNotBlank() } ?: return null
        return File(libDir, BUNDLED_BINARY_NAME)
    }

    /**
     * Fast local-only check used on app launch to locate the bundled `libstockfish.so`.
     * Returns null if the file does not exist or is not a valid non-empty ELF binary.
     */
    fun findInstalledAssets(): StockfishAssets? {
        val candidate = resolveBundledBinaryFile() ?: return null
        if (!isValidBundledBinary(candidate)) {
            return null
        }

        val abi = resolveDeviceAbi() ?: "unknown"
        return StockfishAssets(
            enginePath = candidate.absolutePath,
            nnuePath = null,
            abi = abi,
            sizeBytes = candidate.length()
        )
    }

    /**
     * Verifies `File(applicationInfo.nativeLibraryDir, "libstockfish.so")` exists and is valid.
     * Never downloads or extracts files to `filesDir` or `cacheDir`.
     */
    suspend fun ensureEngineReady(): Result<StockfishAssets> = mutex.withLock {
        withContext(ioDispatcher) {
            _state.value = StockfishState.Checking
            val candidate = resolveBundledBinaryFile()
            if (candidate == null || !candidate.exists() || !candidate.isFile) {
                val err = StockfishError.BinaryNotBundled("Stockfish binary not bundled")
                _state.value = StockfishState.Error(err, retryable = false)
                return@withContext Result.failure(StockfishException(err))
            }

            _state.value = StockfishState.Verifying()
            if (!isValidBundledBinary(candidate)) {
                val err = StockfishError.IoFailure("Bundled Stockfish binary is invalid or corrupt.")
                _state.value = StockfishState.Error(err, retryable = true)
                return@withContext Result.failure(StockfishException(err))
            }

            val assets = StockfishAssets(
                enginePath = candidate.absolutePath,
                nnuePath = null,
                abi = resolveDeviceAbi() ?: "unknown",
                sizeBytes = candidate.length()
            )
            _state.value = StockfishState.Ready(assets)
            Result.success(assets)
        }
    }

    internal fun isValidBundledBinary(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (file.length() <= 0L) return false
        return hasElfMagic(file)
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
}
