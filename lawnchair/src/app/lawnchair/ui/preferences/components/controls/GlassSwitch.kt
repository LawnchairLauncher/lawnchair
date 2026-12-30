package app.lawnchair.ui.preferences.components.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.lawnchair.theme.blur.GlassDrawable

/** A glass toggle whose knob stretches like liquid. The usual switch without liquid glass. */
@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource,
    thumbContent: @Composable () -> Unit,
) {
    if (!GlassDrawable.isLiquidActive()) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
            interactionSource = interactionSource,
            thumbContent = thumbContent,
        )
        return
    }
    val pressed by interactionSource.collectIsPressedAsState()
    val width by animateDpAsState(
        if (pressed) 26.dp else 20.dp,
        spring(dampingRatio = 0.5f, stiffness = 600f),
        label = "stretch",
    )
    val x by animateDpAsState(
        if (checked) 44.dp - width else 2.dp,
        spring(dampingRatio = 0.6f, stiffness = 450f),
        label = "slide",
    )
    val track by animateColorAsState(
        if (checked) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
        },
        label = "track",
    )
    val rim = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.7f), Color.White.copy(alpha = 0.1f)),
    )
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .size(width = 46.dp, height = 24.dp)
            .background(track, CircleShape)
            .border(1.dp, rim, CircleShape)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = x)
                .size(width = width, height = 20.dp)
                .shadow(3.dp, CircleShape)
                .background(
                    Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.82f))),
                    CircleShape,
                ),
        )
    }
}
