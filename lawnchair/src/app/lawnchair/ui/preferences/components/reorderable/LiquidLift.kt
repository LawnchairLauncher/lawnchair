package app.lawnchair.ui.preferences.components.reorderable

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.lawnchair.theme.blur.GlassDrawable

@Composable
fun Modifier.liquidLift(dragging: Boolean): Modifier {
    val target = if (dragging && GlassDrawable.isLiquidActive()) 1f else 0f
    // Different springs for width and height make the jelly wobble.
    val wide by animateFloatAsState(target, spring(dampingRatio = 0.55f, stiffness = 500f), label = "wide")
    val tall by animateFloatAsState(target, spring(dampingRatio = 0.35f, stiffness = 350f), label = "tall")
    return this
        .graphicsLayer {
            scaleX = 1f - 0.03f * wide
            scaleY = 1f + 0.09f * tall
            shadowElevation = 12.dp.toPx() * wide.coerceIn(0f, 1f)
            shape = RoundedCornerShape(24.dp)
            clip = wide > 0.01f
        }
        .drawWithContent {
            drawContent()
            val glass = wide.coerceIn(0f, 1f)
            if (glass > 0.01f) {
                val corner = CornerRadius(24.dp.toPx())
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.18f * glass), Color.Transparent),
                    ),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.7f * glass),
                            Color.White.copy(alpha = 0.08f * glass),
                            Color.White.copy(alpha = 0.45f * glass),
                        ),
                    ),
                    cornerRadius = corner,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }
}
