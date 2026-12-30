package app.lawnchair.ui.preferences.components.layout

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.lawnchair.theme.blur.GlassDrawable

/** Settings rows are slightly see-through with liquid glass. */
fun glassRowAlpha() = if (GlassDrawable.isLiquidActive()) 0.75f else 1f

/** A tinted sheen, a bright glass rim and a springy swell when pressed. */
@Composable
fun Modifier.liquidRow(shape: Shape, source: MutableInteractionSource): Modifier {
    if (!GlassDrawable.isLiquidActive()) return this
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.025f else 1f,
        spring(dampingRatio = 0.4f, stiffness = 500f),
        label = "swell",
    )
    val tint = MaterialTheme.colorScheme.primary
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            val outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(
                outline,
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.14f), Color.Transparent, tint.copy(alpha = 0.10f)),
                ),
            )
            drawOutline(
                outline,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.65f),
                        Color.White.copy(alpha = 0.05f),
                        tint.copy(alpha = 0.35f),
                    ),
                ),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
}
