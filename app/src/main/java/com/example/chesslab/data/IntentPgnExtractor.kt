package com.example.chesslab.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

sealed interface IntentPgnResult {
    data class Success(val pgn: String) : IntentPgnResult
    data class Error(val message: String) : IntentPgnResult
    data object Empty : IntentPgnResult
}

/**
 * Safely extracts PGN text from Android `ACTION_SEND` (share sheet) and `ACTION_VIEW` (open-with)
 * intents. Performs all URI reads strictly off the main thread with a 2 MB size cap and zero
 * broad storage permissions.
 */
object IntentPgnExtractor {

    const val MAX_PGN_BYTES: Int = 2 * 1024 * 1024 // 2 MB

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B\\u200C\\u200D\\u2060\\uFEFF]")
    private val PGN_TAG_LINE_REGEX = Regex("\\[[A-Za-z][A-Za-z0-9_]*\\s+\"[^\"]*\"\\]")
    private val MOVE_NUMBER_REGEX = Regex("\\b1\\.")
    private val URL_ONLY_LINE_REGEX = Regex("^https?://\\S+$")

    fun isShareOrViewIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_SEND || action == Intent.ACTION_VIEW
    }

    suspend fun extract(
        context: Context,
        intent: Intent?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): IntentPgnResult {
        if (intent == null || !isShareOrViewIntent(intent)) {
            return IntentPgnResult.Empty
        }

        // Capture all candidate texts/URIs synchronously before hopping to IO.
        val candidates = collectCandidates(intent)
        if (candidates.isEmpty()) {
            return IntentPgnResult.Empty
        }

        var firstError: String? = null
        for (candidate in candidates) {
            val result = when (candidate) {
                is Candidate.Text -> evaluateText(candidate.value)
                is Candidate.StreamUri -> readUriOffMain(context, candidate.uri, ioDispatcher)
            }
            when (result) {
                is IntentPgnResult.Success -> return result
                is IntentPgnResult.Error -> if (firstError == null) firstError = result.message
                IntentPgnResult.Empty -> Unit
            }
        }

        return if (firstError != null) {
            IntentPgnResult.Error(firstError)
        } else {
            IntentPgnResult.Empty
        }
    }

    private sealed interface Candidate {
        data class Text(val value: CharSequence) : Candidate
        data class StreamUri(val uri: Uri) : Candidate
    }

    private fun collectCandidates(intent: Intent): List<Candidate> {
        val out = mutableListOf<Candidate>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                // 1. clipData first (text or URI items, first readable wins)
                val clip: ClipData? = intent.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        val item = clip.getItemAt(i) ?: continue
                        val text = item.text
                        if (!text.isNullOrBlank()) {
                            out.add(Candidate.Text(text))
                        }
                        val uri = item.uri
                        if (uri != null) {
                            out.add(Candidate.StreamUri(uri))
                        }
                    }
                }
                // 2. EXTRA_TEXT as CharSequence
                val extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
                if (!extraText.isNullOrBlank()) {
                    out.add(Candidate.Text(extraText))
                }
                // 3. EXTRA_STREAM URI
                val extraStream = IntentCompat.getParcelableExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )
                if (extraStream != null) {
                    out.add(Candidate.StreamUri(extraStream))
                }
            }

            Intent.ACTION_VIEW -> {
                val dataUri = intent.data
                if (dataUri != null) {
                    out.add(Candidate.StreamUri(dataUri))
                }
            }
        }
        return out
    }

    private suspend fun readUriOffMain(
        context: Context,
        uri: Uri,
        ioDispatcher: CoroutineDispatcher
    ): IntentPgnResult = withContext(ioDispatcher) {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") {
            return@withContext IntentPgnResult.Error("Unsupported PGN link format.")
        }
        val readResult = runCatching {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext IntentPgnResult.Error("Could not open the shared PGN file.")
            stream.use { readBoundedUtf8(it) }
        }
        readResult.fold(
            onSuccess = { bounded ->
                when (bounded) {
                    is BoundedRead.TooLarge -> IntentPgnResult.Error("Shared PGN file is too large (max 2 MB).")
                    is BoundedRead.Content -> evaluateText(bounded.text)
                }
            },
            onFailure = {
                IntentPgnResult.Error("Could not read the shared PGN file. Permission may have been revoked.")
            }
        )
    }

    private sealed interface BoundedRead {
        data object TooLarge : BoundedRead
        data class Content(val text: String) : BoundedRead
    }

    private fun readBoundedUtf8(input: InputStream): BoundedRead {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_PGN_BYTES) {
                return BoundedRead.TooLarge
            }
            out.write(buffer, 0, read)
        }
        return BoundedRead.Content(out.toString(Charsets.UTF_8.name()))
    }

    private fun evaluateText(raw: CharSequence): IntentPgnResult {
        val rawStr = raw.toString()
        if (rawStr.toByteArray(Charsets.UTF_8).size > MAX_PGN_BYTES) {
            return IntentPgnResult.Error("Shared PGN text is too large (max 2 MB).")
        }
        val sanitized = sanitizePgnText(rawStr) ?: return IntentPgnResult.Empty
        return IntentPgnResult.Success(sanitized)
    }

    /**
     * Cleans shared text while preserving valid PGN headers and move lists.
     * - Strips zero-width characters and normalizes line endings.
     * - If a PGN tag line (e.g. `[Event "..."]` or `[FEN "..."]`) is present, slices from the
     *   first such `[` onward and trims trailing URL-only wrapper lines (e.g. Chess.com links).
     * - Otherwise keeps trimmed text as-is (including movetext-only PGNs like `1. e4 e5 ...`).
     */
    fun sanitizePgnText(raw: String): String? {
        val cleaned = raw
            .replace(ZERO_WIDTH_REGEX, "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (cleaned.isEmpty()) return null

        val tagMatch = PGN_TAG_LINE_REGEX.find(cleaned)
        if (tagMatch != null) {
            val fromTag = cleaned.substring(tagMatch.range.first).trimEnd()
            val lines = fromTag.lines().toMutableList()
            // Trim trailing blank lines or standalone share-wrapper URLs after the game text.
            while (lines.isNotEmpty()) {
                val last = lines.last().trim()
                if (last.isEmpty() || URL_ONLY_LINE_REGEX.matches(last)) {
                    lines.removeAt(lines.lastIndex)
                } else {
                    break
                }
            }
            val result = lines.joinToString("\n").trim()
            return result.ifEmpty { null }
        }

        if (MOVE_NUMBER_REGEX.containsMatchIn(cleaned)) {
            return cleaned
        }

        return cleaned
    }
}
