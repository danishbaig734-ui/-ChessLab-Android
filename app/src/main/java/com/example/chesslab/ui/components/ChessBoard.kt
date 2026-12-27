package com.example.chesslab.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.chesslab.chess.analysis.MoveClassification
import com.example.chesslab.chess.model.GameStatus
import com.example.chesslab.chess.model.Move
import com.example.chesslab.chess.model.Piece
import com.example.chesslab.chess.model.Position
import com.example.chesslab.chess.model.Square
import com.example.ui.theme.BoardColors
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.LocalChessLabExtras
import kotlin.math.floor

private val BOARD_SHAPE = RoundedCornerShape(10.dp)
private val SHAKE_TARGETS = floatArrayOf(10f, -9f, 6f, -4f, 0f)
private val RANK_LABELS = arrayOf("1", "2", "3", "4", "5", "6", "7", "8")
private val FILE_LABELS = arrayOf("a", "b", "c", "d", "e", "f", "g", "h")
private val SLIDE_TWEEN = tween<Float>(durationMillis = 190, easing = FastOutSlowInEasing)
private val CAPTURE_TWEEN = tween<Float>(durationMillis = 360, easing = FastOutSlowInEasing)
private val SELECTION_TWEEN = tween<Float>(durationMillis = 130)
private val SHAKE_TWEEN = tween<Float>(durationMillis = 42)
private const val PIECE_PADDING_FRACTION = 0.08f // 84% piece size centered inside square

@Composable
fun ChessBoard(
    position: Position,
    status: GameStatus,
    lastMove: Move?,
    moveAnimKey: Int,
    selectedSquare: Square?,
    legalTargets: Map<Square, Move>,
    flipped: Boolean,
    showCoordinates: Boolean,
    showLegalMoves: Boolean,
    isExploring: Boolean,
    reducedMotion: Boolean,
    illegalMoveTick: Int,
    onSquareTapped: (Square) -> Unit,
    onPieceDragged: (from: Square, to: Square) -> Unit,
    modifier: Modifier = Modifier,
    lastMoveClassification: MoveClassification? = null,
    bestMoveArrowState: State<BestMoveArrow?>? = null
) {
    val extras = LocalChessLabExtras.current
    val boardColors = extras.boardColors
    val density = LocalDensity.current

    // Keep latest values for derivedStateOf and pointerInput without restarting gesture coroutines.
    val currentPositionState = rememberUpdatedState(position)
    val currentStatusState = rememberUpdatedState(status)
    val currentLastMoveState = rememberUpdatedState(lastMove)
    val currentOnTap = rememberUpdatedState(onSquareTapped)
    val currentOnDrag = rememberUpdatedState(onPieceDragged)

    // Illegal move subtle horizontal nudge (read only inside graphicsLayer lambda)
    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(illegalMoveTick, reducedMotion) {
        if (illegalMoveTick > 0 && !reducedMotion) {
            shakeOffset.snapTo(0f)
            for (i in SHAKE_TARGETS.indices) {
                shakeOffset.animateTo(SHAKE_TARGETS[i], animationSpec = SHAKE_TWEEN)
            }
        } else {
            shakeOffset.snapTo(0f)
        }
    }

    // Derived state so downstream composables only recompose when these outputs actually change
    val checkedKingSquare by remember {
        derivedStateOf {
            when (val st = currentStatusState.value) {
                is GameStatus.Check -> currentPositionState.value.findKing(st.sideInCheck)
                is GameStatus.Checkmate -> currentPositionState.value.findKing(st.winner.opposite)
                else -> null
            }
        }
    }
    val isCheckmate by remember {
        derivedStateOf { currentStatusState.value is GameStatus.Checkmate }
    }
    val isLastMoveCapture by remember {
        derivedStateOf { currentLastMoveState.value?.isCapture == true }
    }

    // Smooth piece slide animation from source -> destination (read only inside graphicsLayer lambda)
    val slideProgress = remember { Animatable(1f) }
    LaunchedEffect(moveAnimKey, reducedMotion) {
        if (currentLastMoveState.value != null && !reducedMotion) {
            slideProgress.snapTo(0f)
            slideProgress.animateTo(targetValue = 1f, animationSpec = SLIDE_TWEEN)
        } else {
            slideProgress.snapTo(1f)
        }
    }

    // Brief capture feedback ring pulse on destination square (read only inside Canvas draw lambda)
    val capturePulse = remember { Animatable(1f) }
    LaunchedEffect(moveAnimKey, reducedMotion) {
        if (isLastMoveCapture && !reducedMotion) {
            capturePulse.snapTo(0f)
            capturePulse.animateTo(targetValue = 1f, animationSpec = CAPTURE_TWEEN)
        } else {
            capturePulse.snapTo(1f)
        }
    }

    // Selection subtle fade-in (read only inside Canvas draw lambda)
    val selectionAlpha = remember { Animatable(1f) }
    LaunchedEffect(selectedSquare, reducedMotion) {
        if (selectedSquare != null && !reducedMotion) {
            selectionAlpha.snapTo(0.35f)
            selectionAlpha.animateTo(1f, animationSpec = SELECTION_TWEEN)
        } else {
            selectionAlpha.snapTo(1f)
        }
    }

    // Drag state: finger offset is read ONLY inside FloatingDraggedPiece graphicsLayer
    val draggingFromState = remember { mutableStateOf<Square?>(null) }
    val draggingPieceState = remember { mutableStateOf<Piece?>(null) }
    val dragFingerPosState = remember { mutableStateOf<Offset?>(null) }

    val borderColor = remember(isCheckmate, isExploring, extras.checkAccent, extras.branchAccent, boardColors.borderColor) {
        when {
            isCheckmate -> extras.checkAccent.copy(alpha = 0.85f)
            isExploring -> extras.branchAccent.copy(alpha = 0.85f)
            else -> boardColors.borderColor
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer { translationX = shakeOffset.value }
            .clip(BOARD_SHAPE)
            .border(width = 1.5.dp, color = borderColor, shape = BOARD_SHAPE)
            .testTag("chessboard")
    ) {
        val boardSizeDp = maxWidth
        val squareSizeDp = boardSizeDp / 8f
        val squareSizePx = with(density) { squareSizeDp.toPx() }
        val squareSizePxState = rememberUpdatedState(squareSizePx)

        // Layer 1: Static squares + coordinates drawn once per palette/flip/size change
        StaticBoardBackground(
            boardColors = boardColors,
            flipped = flipped,
            showCoordinates = showCoordinates,
            squareSizeDp = squareSizeDp,
            modifier = Modifier.fillMaxSize()
        )

        // Layer 2: Square overlays (last move, selection pulse, check glow, capture ring pulse)
        BoardHighlightsLayer(
            lastMove = lastMove,
            selectedSquare = selectedSquare,
            checkedKingSquare = checkedKingSquare,
            isCheckmate = isCheckmate,
            isExploring = isExploring,
            flipped = flipped,
            boardColors = boardColors,
            checkAccent = extras.checkAccent,
            selectionAlpha = selectionAlpha,
            capturePulse = capturePulse,
            modifier = Modifier.fillMaxSize()
        )

        // Layer 3: Gesture layer using updated state references so pointerInput never restarts per move
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(flipped) {
                    detectTapGestures { tapOffset ->
                        val sqPx = squareSizePxState.value
                        if (sqPx <= 0f) return@detectTapGestures
                        val sq = offsetToSquare(tapOffset, sqPx, flipped) ?: return@detectTapGestures
                        currentOnTap.value(sq)
                    }
                }
                .pointerInput(flipped) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val sqPx = squareSizePxState.value
                            if (sqPx <= 0f) return@detectDragGestures
                            val sq = offsetToSquare(startOffset, sqPx, flipped) ?: return@detectDragGestures
                            val pos = currentPositionState.value
                            val piece = pos.pieceAt(sq)
                            if (piece != null && piece.color == pos.sideToMove) {
                                draggingFromState.value = sq
                                draggingPieceState.value = piece
                                dragFingerPosState.value = startOffset
                                currentOnTap.value(sq)
                            }
                        },
                        onDrag = { change, _ ->
                            if (draggingFromState.value != null) {
                                change.consume()
                                dragFingerPosState.value = change.position
                            }
                        },
                        onDragEnd = {
                            val from = draggingFromState.value
                            val endPos = dragFingerPosState.value
                            draggingFromState.value = null
                            draggingPieceState.value = null
                            dragFingerPosState.value = null
                            val sqPx = squareSizePxState.value
                            if (from != null && endPos != null && sqPx > 0f) {
                                val to = offsetToSquare(endPos, sqPx, flipped)
                                if (to != null && to != from) {
                                    currentOnDrag.value(from, to)
                                }
                            }
                        },
                        onDragCancel = {
                            draggingFromState.value = null
                            draggingPieceState.value = null
                            dragFingerPosState.value = null
                        }
                    )
                }
        )

        // Layer 4: Isolated piece rendering layer (zero animated state reads in composition)
        PiecesLayer(
            position = position,
            lastMove = lastMove,
            flipped = flipped,
            squareSizeDp = squareSizeDp,
            squareSizePx = squareSizePx,
            slideProgress = slideProgress,
            draggingFromState = draggingFromState,
            modifier = Modifier.fillMaxSize()
        )

        // Layer 4.3: Best-move arrow overlay above pieces (reads arrow state strictly in draw phase)
        if (bestMoveArrowState != null) {
            BestMoveArrowOverlayLayer(
                arrowState = bestMoveArrowState,
                flipped = flipped,
                arrowColor = extras.wonAccent.copy(alpha = BestMoveArrowDefaults.ARROW_ALPHA),
                modifier = Modifier
                    .matchParentSize()
                    .zIndex(4.3f)
            )
        }

        // Layer 4.5: On-board move classification badge anchored at the top-right corner of lastMove.to
        if (lastMove != null && lastMoveClassification != null) {
            MoveClassificationBadgeLayer(
                targetSquare = lastMove.to,
                classification = lastMoveClassification,
                moveAnimKey = moveAnimKey,
                flipped = flipped,
                reducedMotion = reducedMotion,
                squareSizeDp = squareSizeDp,
                squareSizePx = squareSizePx,
                draggingFromState = draggingFromState,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(4.5f)
            )
        }

        // Layer 5: Legal move dots & capture rings rendered above pieces so indicators are never occluded
        if (showLegalMoves && legalTargets.isNotEmpty()) {
            LegalMovesOverlayLayer(
                position = position,
                legalTargets = legalTargets,
                flipped = flipped,
                boardColors = boardColors,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(5f)
            )
        }

        // Layer 6: Floating dragged piece under finger (position updated strictly in graphicsLayer)
        FloatingDraggedPiece(
            draggingPieceState = draggingPieceState,
            dragFingerPosState = dragFingerPosState,
            squareSizeDp = squareSizeDp
        )
    }
}

@Composable
private fun StaticBoardBackground(
    boardColors: BoardColors,
    flipped: Boolean,
    showCoordinates: Boolean,
    squareSizeDp: Dp,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    val coordFontSize = remember(squareSizeDp) {
        (squareSizeDp.value * 0.21f).coerceIn(7.5f, 11f).sp
    }

    Box(
        modifier = modifier.drawWithCache {
            val sqW = size.width / 8f
            val sqH = size.height / 8f
            val lightColor = boardColors.lightSquare
            val darkColor = boardColors.darkSquare
            val coordOnLight = boardColors.coordOnLight
            val coordOnDark = boardColors.coordOnDark
            val sqSize = Size(sqW, sqH)

            val rankLayouts = if (showCoordinates) {
                Array(8) { row ->
                    val rank = if (flipped) row else 7 - row
                    val firstFile = if (flipped) 7 else 0
                    val isLight = ((firstFile + rank) and 1) == 1
                    textMeasurer.measure(
                        text = RANK_LABELS[rank],
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = coordFontSize,
                            color = if (isLight) coordOnLight else coordOnDark
                        )
                    )
                }
            } else null

            val fileLayouts = if (showCoordinates) {
                Array(8) { col ->
                    val file = if (flipped) 7 - col else col
                    val bottomRank = if (flipped) 7 else 0
                    val isLight = ((file + bottomRank) and 1) == 1
                    textMeasurer.measure(
                        text = FILE_LABELS[file],
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = coordFontSize,
                            color = if (isLight) coordOnLight else coordOnDark
                        )
                    )
                }
            } else null

            val rankPadX = 2.5.dp.toPx()
            val rankPadY = 1.dp.toPx()
            val fileInsetX = sqW * 0.24f
            val fileInsetY = sqH * 0.28f

            onDrawBehind {
                for (row in 0..7) {
                    val rank = if (flipped) row else 7 - row
                    val topY = row * sqH
                    for (col in 0..7) {
                        val file = if (flipped) 7 - col else col
                        val isLight = ((file + rank) and 1) == 1
                        drawRect(
                            color = if (isLight) lightColor else darkColor,
                            topLeft = Offset(col * sqW, topY),
                            size = sqSize
                        )
                    }
                }
                if (rankLayouts != null && fileLayouts != null) {
                    for (row in 0..7) {
                        drawText(
                            textLayoutResult = rankLayouts[row],
                            topLeft = Offset(rankPadX, row * sqH + rankPadY)
                        )
                    }
                    val fileTopY = size.height - fileInsetY
                    for (col in 0..7) {
                        drawText(
                            textLayoutResult = fileLayouts[col],
                            topLeft = Offset((col + 1) * sqW - fileInsetX, fileTopY)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun BoardHighlightsLayer(
    lastMove: Move?,
    selectedSquare: Square?,
    checkedKingSquare: Square?,
    isCheckmate: Boolean,
    isExploring: Boolean,
    flipped: Boolean,
    boardColors: BoardColors,
    checkAccent: Color,
    selectionAlpha: Animatable<Float, *>,
    capturePulse: Animatable<Float, *>,
    modifier: Modifier = Modifier
) {
    val checkGradientColors = remember(checkAccent, isCheckmate) {
        listOf(
            checkAccent.copy(alpha = if (isCheckmate) 0.96f else 0.88f),
            checkAccent.copy(alpha = if (isCheckmate) 0.62f else 0.44f),
            Color.Transparent
        )
    }

    Canvas(modifier = modifier) {
        val sqW = size.width / 8f
        val sqH = size.height / 8f
        val sqSize = Size(sqW, sqH)

        // Last move highlight (at most 2 rectangles instead of looping all 64 squares)
        if (lastMove != null) {
            drawLastMoveSquare(lastMove.from, flipped, isExploring, boardColors, sqW, sqH, sqSize)
            drawLastMoveSquare(lastMove.to, flipped, isExploring, boardColors, sqW, sqH, sqSize)
        }

        // Selected square (reads selectionAlpha strictly in draw phase)
        if (selectedSquare != null) {
            val col = if (flipped) 7 - selectedSquare.file else selectedSquare.file
            val row = if (flipped) selectedSquare.rank else 7 - selectedSquare.rank
            drawRect(
                color = boardColors.selectedSquare.copy(
                    alpha = boardColors.selectedSquare.alpha * selectionAlpha.value
                ),
                topLeft = Offset(col * sqW, row * sqH),
                size = sqSize
            )
        }

        // Check / checkmate radial highlight under king
        if (checkedKingSquare != null) {
            val col = if (flipped) 7 - checkedKingSquare.file else checkedKingSquare.file
            val row = if (flipped) checkedKingSquare.rank else 7 - checkedKingSquare.rank
            val topLeft = Offset(col * sqW, row * sqH)
            val center = Offset(topLeft.x + sqW / 2f, topLeft.y + sqH / 2f)
            drawRect(
                brush = Brush.radialGradient(
                    colors = checkGradientColors,
                    center = center,
                    radius = sqW * (if (isCheckmate) 0.72f else 0.60f)
                ),
                topLeft = topLeft,
                size = sqSize
            )
            if (isCheckmate) {
                drawCircle(
                    color = checkAccent,
                    radius = sqW * 0.45f,
                    center = center,
                    style = Stroke(width = sqW * 0.065f)
                )
            }
        }

        // Brief capture feedback ring pulse (reads capturePulse strictly in draw phase)
        if (lastMove != null && lastMove.isCapture) {
            val p = capturePulse.value
            if (p < 0.99f) {
                val col = if (flipped) 7 - lastMove.to.file else lastMove.to.file
                val row = if (flipped) lastMove.to.rank else 7 - lastMove.to.rank
                val center = Offset(col * sqW + sqW / 2f, row * sqH + sqH / 2f)
                drawCircle(
                    color = Color.White.copy(alpha = (1f - p) * 0.72f),
                    radius = sqW * (0.26f + p * 0.28f),
                    center = center,
                    style = Stroke(width = sqW * (0.09f * (1f - p * 0.6f)))
                )
            }
        }

    }
}

@Composable
private fun LegalMovesOverlayLayer(
    position: Position,
    legalTargets: Map<Square, Move>,
    flipped: Boolean,
    boardColors: BoardColors,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sqW = size.width / 8f
        val sqH = size.height / 8f
        val dotRadius = sqW * 0.165f
        val ringRadius = sqW * 0.44f
        val ringStroke = Stroke(width = sqW * 0.085f)
        for ((sq, legalMove) in legalTargets) {
            val col = if (flipped) 7 - sq.file else sq.file
            val row = if (flipped) sq.rank else 7 - sq.rank
            val center = Offset(col * sqW + sqW / 2f, row * sqH + sqH / 2f)
            val targetOccupied = position.pieceAt(sq) != null || legalMove.isEnPassant
            if (targetOccupied) {
                drawCircle(
                    color = boardColors.captureRing,
                    radius = ringRadius,
                    center = center,
                    style = ringStroke
                )
            } else {
                drawCircle(
                    color = boardColors.legalDot,
                    radius = dotRadius,
                    center = center
                )
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLastMoveSquare(
    sq: Square,
    flipped: Boolean,
    isExploring: Boolean,
    boardColors: BoardColors,
    sqW: Float,
    sqH: Float,
    sqSize: Size
) {
    val col = if (flipped) 7 - sq.file else sq.file
    val row = if (flipped) sq.rank else 7 - sq.rank
    val isLight = sq.isLight
    val color = if (isExploring) {
        if (isLight) boardColors.explorationLastMoveLight else boardColors.explorationLastMoveDark
    } else {
        if (isLight) boardColors.lastMoveLight else boardColors.lastMoveDark
    }
    drawRect(color = color, topLeft = Offset(col * sqW, row * sqH), size = sqSize)
}

@Composable
private fun PiecesLayer(
    position: Position,
    lastMove: Move?,
    flipped: Boolean,
    squareSizeDp: Dp,
    squareSizePx: Float,
    slideProgress: Animatable<Float, *>,
    draggingFromState: State<Square?>,
    modifier: Modifier = Modifier
) {
    val piecePadding = squareSizeDp * PIECE_PADDING_FRACTION
    val squares = position.squares

    Box(modifier = modifier) {
        for (i in 0 until 64) {
            val piece = squares[i] ?: continue
            val sq = Square.ofIndex(i)
            key(i) {
                val targetCol = if (flipped) 7 - sq.file else sq.file
                val targetRow = if (flipped) sq.rank else 7 - sq.rank
                val baseOffsetX = targetCol * squareSizePx
                val baseOffsetY = targetRow * squareSizePx
                val isLastMovedPiece = lastMove != null && lastMove.to == sq
                val slideDeltaX = if (isLastMovedPiece) {
                    val fromCol = if (flipped) 7 - lastMove.from.file else lastMove.from.file
                    (fromCol - targetCol) * squareSizePx
                } else 0f
                val slideDeltaY = if (isLastMovedPiece) {
                    val fromRow = if (flipped) lastMove.from.rank else 7 - lastMove.from.rank
                    (fromRow - targetRow) * squareSizePx
                } else 0f
                val pieceDesc = remember(piece, sq) {
                    "${piece.color.displayName} ${piece.type.displayName} on ${sq.algebraic}"
                }

                Box(
                    modifier = Modifier
                        .zIndex(if (isLastMovedPiece) 4f else 1f)
                        .graphicsLayer {
                            val inv = if (isLastMovedPiece) 1f - slideProgress.value else 0f
                            translationX = baseOffsetX + slideDeltaX * inv
                            translationY = baseOffsetY + slideDeltaY * inv
                            alpha = if (draggingFromState.value == sq) 0.28f else 1f
                        }
                        .size(squareSizeDp)
                        .padding(piecePadding)
                        .testTag("piece_${sq.algebraic}")
                        .semantics { contentDescription = pieceDesc },
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = piece.drawableRes()),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingDraggedPiece(
    draggingPieceState: State<Piece?>,
    dragFingerPosState: State<Offset?>,
    squareSizeDp: Dp
) {
    val activeDragPiece = draggingPieceState.value ?: return
    val dragSize = squareSizeDp * 1.18f
    val halfPx = with(LocalDensity.current) { (dragSize / 2f).toPx() }
    Image(
        painter = painterResource(id = activeDragPiece.drawableRes()),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .zIndex(10f)
            .size(dragSize)
            .graphicsLayer {
                val finger = dragFingerPosState.value
                if (finger == null) {
                    alpha = 0f
                } else {
                    alpha = 1f
                    translationX = finger.x - halfPx
                    translationY = finger.y - halfPx
                }
            }
    )
}

@Composable
private fun MoveClassificationBadgeLayer(
    targetSquare: Square,
    classification: MoveClassification,
    moveAnimKey: Int,
    flipped: Boolean,
    reducedMotion: Boolean,
    squareSizeDp: Dp,
    squareSizePx: Float,
    draggingFromState: State<Square?>,
    modifier: Modifier = Modifier
) {
    val badgeSizeDp = remember(squareSizeDp) {
        (squareSizeDp * 0.50f).coerceIn(18.dp, 28.dp)
    }
    val density = LocalDensity.current
    val badgeSizePx = with(density) { badgeSizeDp.toPx() }
    val edgePadPx = with(density) { 1.5.dp.toPx() }
    val boardSizePx = squareSizePx * 8f

    val col = if (flipped) 7 - targetSquare.file else targetSquare.file
    val row = if (flipped) targetSquare.rank else 7 - targetSquare.rank
    val maxOffset = (boardSizePx - badgeSizePx - edgePadPx).coerceAtLeast(edgePadPx)
    val targetX = ((col + 1) * squareSizePx - badgeSizePx * 0.54f).coerceIn(edgePadPx, maxOffset)
    val targetY = (row * squareSizePx - badgeSizePx * 0.46f).coerceIn(edgePadPx, maxOffset)

    val badgeScale = remember { Animatable(1f) }
    LaunchedEffect(moveAnimKey, classification, reducedMotion) {
        if (reducedMotion) {
            badgeScale.snapTo(1f)
        } else {
            badgeScale.snapTo(0.45f)
            badgeScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = Spring.StiffnessMedium
                )
            )
        }
    }

    val badgeDesc = remember(classification, targetSquare) {
        "${classificationLabel(classification)} on ${targetSquare.algebraic}"
    }

    Box(modifier = modifier) {
        Image(
            painter = painterResource(id = classificationDrawableRes(classification)),
            contentDescription = badgeDesc,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(badgeSizeDp)
                .graphicsLayer {
                    translationX = targetX
                    translationY = targetY
                    val s = badgeScale.value
                    scaleX = s
                    scaleY = s
                    alpha = if (draggingFromState.value == targetSquare) {
                        0f
                    } else {
                        ((s - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    }
                }
                .testTag("board_classification_badge")
        )
    }
}

@Composable
private fun BestMoveArrowOverlayLayer(
    arrowState: State<BestMoveArrow?>,
    flipped: Boolean,
    arrowColor: Color,
    modifier: Modifier = Modifier
) {
    val geometry = remember { BestMoveArrowGeometry() }
    val cachedStroke = remember { arrayOfNulls<Stroke>(1) }
    val cachedStrokeWidth = remember { floatArrayOf(-1f) }

    Canvas(
        modifier = modifier.testTag("best_move_arrow_overlay")
    ) {
        val arrow = arrowState.value ?: return@Canvas
        if (!geometry.updateIfChanged(arrow, flipped, size.width, size.height)) return@Canvas

        val strokeWidth = geometry.shaftWidthPx
        var stroke = cachedStroke[0]
        if (stroke == null || cachedStrokeWidth[0] != strokeWidth) {
            stroke = Stroke(
                width = strokeWidth,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            cachedStroke[0] = stroke
            cachedStrokeWidth[0] = strokeWidth
        }

        drawPath(
            path = geometry.shaftPath,
            color = arrowColor,
            style = stroke
        )
        drawPath(
            path = geometry.headPath,
            color = arrowColor
        )
    }
}

private fun offsetToSquare(offset: Offset, squareSizePx: Float, flipped: Boolean): Square? {
    val col = floor(offset.x / squareSizePx).toInt()
    val row = floor(offset.y / squareSizePx).toInt()
    if (col !in 0..7 || row !in 0..7) return null
    val file = if (flipped) 7 - col else col
    val rank = if (flipped) row else 7 - row
    return Square.of(file, rank)
}
