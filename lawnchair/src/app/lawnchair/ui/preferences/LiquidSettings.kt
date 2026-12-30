package app.lawnchair.ui.preferences

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.lawnchair.theme.blur.GlassDrawable

/**
 * Tints every settings surface like liquid glass, so pages, cards, sheets, dialogs
 * and menus match. Does nothing unless liquid glass is in use.
 */
@Composable
fun LiquidSettings(content: @Composable () -> Unit) {
    if (!GlassDrawable.isLiquidActive()) {
        content()
        return
    }
    val colors = MaterialTheme.colorScheme
    val tint = colors.primary

    fun glass(base: Color, amount: Float, alpha: Float = 1f) =
        lerp(base, tint, amount).copy(alpha = alpha)

    MaterialTheme(
        colorScheme = colors.copy(
            // Pages stay solid, so one does not show through another while they slide.
            background = glass(colors.background, 0.07f),
            surface = glass(colors.surface, 0.07f),
            surfaceContainerLowest = glass(colors.surfaceContainerLowest, 0.06f, 0.82f),
            surfaceContainerLow = glass(colors.surfaceContainerLow, 0.08f, 0.88f),
            surfaceContainer = glass(colors.surfaceContainer, 0.09f, 0.9f),
            surfaceContainerHigh = glass(colors.surfaceContainerHigh, 0.10f, 0.92f),
            surfaceContainerHighest = glass(colors.surfaceContainerHighest, 0.11f, 0.92f),
            outlineVariant = lerp(colors.outlineVariant, Color.White, 0.4f),
        ),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        // One soft reflection across the whole screen.
        Box(
            Modifier.drawWithContent {
                drawContent()
                drawRect(
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.07f),
                            Color.Transparent,
                            tint.copy(alpha = 0.05f),
                        ),
                    ),
                )
            },
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}
