package app.lawnchair.ui.preferences.components.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import app.lawnchair.theme.blur.GlassDrawable

private val rim = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.8f), Color.White.copy(alpha = 0.15f)),
)

/** The body shared by glass radio buttons and checkboxes. */
@Composable
private fun GlassMark(
    on: Boolean,
    enabled: Boolean,
    shape: Shape,
    mark: @Composable () -> Unit,
) {
    val fill by animateColorAsState(
        if (on) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        },
        label = "fill",
    )
    val pop by animateFloatAsState(
        if (on) 1f else 0f,
        spring(dampingRatio = 0.4f, stiffness = 500f),
        label = "pop",
    )
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .size(22.dp)
            .background(fill, shape)
            .border(1.dp, rim, shape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.scale(pop.coerceAtLeast(0f))) {
            mark()
        }
    }
}

@Composable
fun GlassRadio(selected: Boolean, onClick: (() -> Unit)?, enabled: Boolean = true) {
    if (!GlassDrawable.isLiquidActive()) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        return
    }
    GlassMark(selected, enabled, CircleShape) {
        Box(Modifier.size(10.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape))
    }
}

@Composable
fun GlassCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?) {
    if (!GlassDrawable.isLiquidActive()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        return
    }
    GlassMark(checked, true, RoundedCornerShape(7.dp)) {
        Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Color.White)
    }
}

/** A slider knob that swells into a clear lens while held. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSliderThumb(source: MutableInteractionSource, enabled: Boolean) {
    if (!GlassDrawable.isLiquidActive()) {
        SliderDefaults.Thumb(interactionSource = source, enabled = enabled)
        return
    }
    val pressed by source.collectIsPressedAsState()
    val dragged by source.collectIsDraggedAsState()
    val held = pressed || dragged
    val width by animateDpAsState(
        if (held) 36.dp else 28.dp,
        spring(dampingRatio = 0.45f, stiffness = 500f),
        label = "width",
    )
    val body by animateFloatAsState(if (held) 0.45f else 0.95f, label = "clear")
    // A fixed box, so the track doesn't move while the knob stretches.
    Box(Modifier.size(width = 36.dp, height = 24.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(width = width, height = 20.dp)
                .shadow(if (held) 0.dp else 3.dp, CircleShape)
                .background(Color.White.copy(alpha = body), CircleShape)
                .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), CircleShape),
        )
    }
}
