package com.example.chesslab.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.chesslab.chess.analysis.EvalBarMapper
import com.example.chesslab.chess.analysis.EvalState
import com.example.ui.theme.JetBrainsMono
import kotlin.math.abs

private val EVAL_BAR_SHAPE = RoundedCornerShape(8.dp)
private val LIGHT_TRACK_COLOR = Color(0xFFF0F1EC)
private val DARK_TRACK_COLOR = Color(0xFF23272B)
private val UNANALYZED_LIGHT_GRAY = Color(0xFF777D83)
private val UNANALYZED_DARK_GRAY = Color(0xFF5D6369)
private val MIDPOINT_TICK_COLOR = Color(0x667C858E)
private val LABEL_ON_LIGHT = Color(0xFF1A1E22)
private val LABEL_ON_DARK = Color(0xFFECEFE9)

/**
 * Vertical evaluation bar displaying White's logistic win probability.
 *
 * Performance & recomposition guarantees:
 * - Only recomposes when its own inputs ([evalState], [flipped], [reducedMotion], [borderColor]) change.
 * - [animatedWhiteFraction] is read strictly inside `Modifier.drawBehind` (draw phase only) with zero
 *   object allocations per frame, so bar animations never recompose the board or any piece composable.
 */
@Composable
fun EvaluationBar(
    evalState: EvalState,
    flipped: Boolean,
    reducedMotion: Boolean,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    val targetFraction = EvalBarMapper.whiteWinProbability(evalState)
    val animatedWhiteFraction = remember { Animatable(targetFraction) }

    LaunchedEffect(targetFraction, reducedMotion) {
        if (reducedMotion) {
            animatedWhiteFraction.snapTo(targetFraction)
        } else {
            val delta = abs(targetFraction - animatedWhiteFraction.value)
            if (delta > 0.0005f) {
                val durationMs = if (delta > 0.35f) 280 else 220
                animatedWhiteFraction.animateTo(
                    targetValue = targetFraction,
                    animationSpec = tween(
                        durationMillis = durationMs,
                        easing = FastOutSlowInEasing
                    )
                )
            } else {
                animatedWhiteFraction.snapTo(targetFraction)
            }
        }
    }

    val isUnanalyzed = evalState is EvalState.Unanalyzed
    val whiteTrackColor = if (isUnanalyzed) UNANALYZED_LIGHT_GRAY else LIGHT_TRACK_COLOR
    val blackTrackColor = if (isUnanalyzed) UNANALYZED_DARK_GRAY else DARK_TRACK_COLOR

    val labelText = remember(evalState) { EvalBarMapper.formatLabel(evalState) }
    val accessibleDesc = remember(evalState) { EvalBarMapper.contentDescription(evalState) }

    val whiteAtBottom = !flipped
    val whiteHasMajority = targetFraction >= 0.5f
    val placeLabelAtBottom = when {
        isUnanalyzed -> true
        whiteAtBottom -> whiteHasMajority
        else -> !whiteHasMajority
    }
    val labelColor = when {
        isUnanalyzed -> LABEL_ON_DARK
        whiteHasMajority -> LABEL_ON_LIGHT
        else -> LABEL_ON_DARK
    }

    val tickStrokePx = with(LocalDensity.current) { 1.dp.toPx() }

    Box(
        modifier = modifier
            .clip(EVAL_BAR_SHAPE)
            .border(width = 1.dp, color = borderColor, shape = EVAL_BAR_SHAPE)
            .drawBehind {
                // Read animated fraction strictly in the draw phase; zero object allocations.
                val whiteShare = animatedWhiteFraction.value.coerceIn(0f, 1f)
                val w = size.width
                val h = size.height
                val whiteHeight = h * whiteShare
                val blackHeight = h - whiteHeight

                if (flipped) {
                    // Flipped: Black at bottom, White grows from top.
                    if (whiteHeight > 0f) {
                        drawRect(
                            color = whiteTrackColor,
                            topLeft = Offset.Zero,
                            size = Size(w, whiteHeight)
                        )
                    }
                    if (blackHeight > 0f) {
                        drawRect(
                            color = blackTrackColor,
                            topLeft = Offset(0f, whiteHeight),
                            size = Size(w, blackHeight)
                        )
                    }
                } else {
                    // Standard: White grows from bottom, Black at top.
                    if (blackHeight > 0f) {
                        drawRect(
                            color = blackTrackColor,
                            topLeft = Offset.Zero,
                            size = Size(w, blackHeight)
                        )
                    }
                    if (whiteHeight > 0f) {
                        drawRect(
                            color = whiteTrackColor,
                            topLeft = Offset(0f, blackHeight),
                            size = Size(w, whiteHeight)
                        )
                    }
                }

                // Subtle 50% midpoint tick
                val midY = h * 0.5f
                drawLine(
                    color = MIDPOINT_TICK_COLOR,
                    start = Offset(0f, midY),
                    end = Offset(w, midY),
                    strokeWidth = tickStrokePx
                )
            }
            .semantics { contentDescription = accessibleDesc }
            .testTag("evaluation_bar")
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 2.dp, vertical = 5.dp),
            contentAlignment = if (placeLabelAtBottom) Alignment.BottomCenter else Alignment.TopCenter
        ) {
            Text(
                text = labelText,
                fontFamily = JetBrainsMono,
                fontWeight = FontWeight.Bold,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                letterSpacing = (-0.3).sp,
                color = labelColor,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("evaluation_bar_label")
            )
        }
    }
}
