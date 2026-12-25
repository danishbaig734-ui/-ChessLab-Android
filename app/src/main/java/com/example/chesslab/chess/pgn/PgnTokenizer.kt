package com.example.chesslab.chess.pgn

/**
 * Splits raw PGN text into one or more individual games and tokenizes headers + movetext.
 * Handles glued header pairs (`][`), glued movetext (`]1.`), glued move numbers (`Kxf72.`),
 * brace comments, semicolon comments, NAGs, and nested variations cleanly.
 */
object PgnTokenizer {

    sealed interface MoveToken {
        data class MoveNumber(val number: Int, val isBlackContinuation: Boolean) : MoveToken
        data class San(val text: String) : MoveToken
        data class Comment(val text: String) : MoveToken
        data class Nag(val text: String) : MoveToken
        data class Result(val text: String) : MoveToken
    }

    data class RawGame(
        val headers: LinkedHashMap<String, String>,
        val moveText: String,
        val rawBlock: String
    )

    private val HEADER_REGEX = Regex("""^\s*\[\s*([A-Za-z0-9_]+)\s+"((?:[^"\\]|\\.)*)"\s*\]""")
    private val GLUED_MOVE_NUMBER_REGEX = Regex(
        """^((?:O-O-O|O-O|[NBRQK]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?)[+#!?]*)(\d+)(\.+)$"""
    )
    private val PURE_MOVE_NUMBER_REGEX = Regex("""^(\d+)(\.+)$""")
    private val RESULT_TOKENS = setOf("1-0", "0-1", "1/2-1/2", "*")

    /**
     * Splits a PGN file containing one or more games into individual [RawGame] blocks.
     */
    fun splitGames(input: String): List<RawGame> {
        val text = input
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (text.isEmpty()) return emptyList()

        val games = mutableListOf<RawGame>()
        var idx = 0
        val len = text.length

        while (idx < len) {
            // Skip leading whitespace
            while (idx < len && text[idx].isWhitespace()) idx++
            if (idx >= len) break

            val gameStart = idx
            val headers = LinkedHashMap<String, String>()

            // Parse consecutive header tags (handles glued `][` too)
            while (idx < len) {
                while (idx < len && text[idx].isWhitespace()) idx++
                if (idx >= len || text[idx] != '[') break

                val slice = text.substring(idx)
                val match = HEADER_REGEX.find(slice)
                if (match != null) {
                    val key = match.groupValues[1]
                    val value = match.groupValues[2]
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\")
                    headers[key] = value
                    idx += match.value.length
                } else {
                    break
                }
            }

            // Read movetext until the next top-level header tag `[` outside comments/variations
            val moveStart = idx
            var inBraceComment = false
            var inLineComment = false
            var variationDepth = 0

            while (idx < len) {
                val c = text[idx]
                when {
                    inLineComment -> {
                        if (c == '\n') inLineComment = false
                    }
                    inBraceComment -> {
                        if (c == '}') inBraceComment = false
                    }
                    c == '{' -> inBraceComment = true
                    c == ';' -> inLineComment = true
                    c == '(' -> variationDepth++
                    c == ')' -> if (variationDepth > 0) variationDepth--
                    c == '[' && variationDepth == 0 -> {
                        // Look ahead to confirm this starts a PGN header tag (new game!)
                        if (HEADER_REGEX.find(text.substring(idx)) != null) {
                            break
                        }
                    }
                }
                idx++
            }

            val moveText = text.substring(moveStart, idx).trim()
            val rawBlock = text.substring(gameStart, idx).trim()

            if (headers.isNotEmpty() || moveText.isNotEmpty()) {
                games.add(RawGame(headers = headers, moveText = moveText, rawBlock = rawBlock))
            }
        }

        return games
    }

    /**
     * Tokenizes the mainline movetext of a single game.
     * Nested RAV variations `(...)` are parsed and skipped without breaking mainline state.
     */
    fun tokenizeMoveText(moveText: String): Result<List<MoveToken>> {
        val tokens = mutableListOf<MoveToken>()
        var i = 0
        val n = moveText.length
        var variationDepth = 0

        while (i < n) {
            val c = moveText[i]
            when {
                c.isWhitespace() -> i++
                c == '{' -> {
                    val end = moveText.indexOf('}', startIndex = i + 1)
                    if (end == -1) {
                        return Result.failure(IllegalArgumentException("Unclosed comment '{' in PGN movetext"))
                    }
                    if (variationDepth == 0) {
                        val comment = moveText.substring(i + 1, end).trim()
                        if (comment.isNotEmpty()) {
                            tokens.add(MoveToken.Comment(comment))
                        }
                    }
                    i = end + 1
                }
                c == ';' -> {
                    val end = moveText.indexOf('\n', startIndex = i + 1).let { if (it == -1) n else it }
                    if (variationDepth == 0) {
                        val comment = moveText.substring(i + 1, end).trim()
                        if (comment.isNotEmpty()) {
                            tokens.add(MoveToken.Comment(comment))
                        }
                    }
                    i = end + 1
                }
                c == '(' -> {
                    variationDepth++
                    i++
                }
                c == ')' -> {
                    if (variationDepth == 0) {
                        return Result.failure(IllegalArgumentException("Unexpected closing parenthesis ')' in PGN movetext"))
                    }
                    variationDepth--
                    i++
                }
                c == '$' -> {
                    val start = i
                    i++
                    while (i < n && moveText[i].isDigit()) i++
                    if (variationDepth == 0) {
                        tokens.add(MoveToken.Nag(moveText.substring(start, i)))
                    }
                }
                else -> {
                    val start = i
                    while (
                        i < n &&
                        !moveText[i].isWhitespace() &&
                        moveText[i] !in charArrayOf('{', '}', ';', '(', ')', '$')
                    ) {
                        i++
                    }
                    val raw = moveText.substring(start, i)
                    if (variationDepth == 0) {
                        emitWordTokens(raw, tokens)
                    }
                }
            }
        }

        if (variationDepth != 0) {
            return Result.failure(IllegalArgumentException("Unclosed variation '(' in PGN movetext"))
        }

        return Result.success(tokens)
    }

    private fun emitWordTokens(raw: String, out: MutableList<MoveToken>) {
        if (raw.isEmpty() || raw == "..." || raw == ".") return

        if (raw in RESULT_TOKENS) {
            out.add(MoveToken.Result(raw))
            return
        }

        // Check for pure move number like `1.` or `12...`
        val pureNum = PURE_MOVE_NUMBER_REGEX.matchEntire(raw)
        if (pureNum != null) {
            val num = pureNum.groupValues[1].toIntOrNull()
            val dots = pureNum.groupValues[2]
            if (num != null) {
                out.add(MoveToken.MoveNumber(num, isBlackContinuation = dots.length >= 2))
            }
            return
        }

        // Handle glued move number prefix like `1.e4` or `12...Nf6`
        val prefixMatch = Regex("""^(\d+)(\.+)(.+)$""").matchEntire(raw)
        if (prefixMatch != null) {
            val num = prefixMatch.groupValues[1].toIntOrNull()
            val dots = prefixMatch.groupValues[2]
            val rest = prefixMatch.groupValues[3]
            if (num != null) {
                out.add(MoveToken.MoveNumber(num, isBlackContinuation = dots.length >= 2))
            }
            emitWordTokens(rest, out)
            return
        }

        // Handle glued move number suffix like `Kxf72.` -> `Kxf7` + `MoveNumber(2)`
        // This happens commonly when Chess.com PGNs are pasted without newlines/spaces.
        val gluedSuffix = GLUED_MOVE_NUMBER_REGEX.matchEntire(raw)
        if (gluedSuffix != null) {
            val sanPart = gluedSuffix.groupValues[1]
            val numPart = gluedSuffix.groupValues[2].toIntOrNull()
            val dotsPart = gluedSuffix.groupValues[3]
            // Avoid splitting something like `0-1` or pure digits
            if (sanPart.any { it.isLetter() } && numPart != null) {
                out.add(MoveToken.San(sanPart))
                out.add(MoveToken.MoveNumber(numPart, isBlackContinuation = dotsPart.length >= 2))
                return
            }
        }

        // Handle trailing result glued directly to a SAN move (e.g. `Qxd2+0-1` or `Qh5#1-0`)
        for (res in listOf("1/2-1/2", "1-0", "0-1")) {
            if (raw.endsWith(res) && raw.length > res.length) {
                emitWordTokens(raw.removeSuffix(res), out)
                out.add(MoveToken.Result(res))
                return
            }
        }

        out.add(MoveToken.San(raw))
    }
}
