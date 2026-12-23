package app.lawnchair.ui.preferences.components

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lawnchair.icons.shape.IconShape
import com.android.launcher3.R
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun CropIconDialog(
    bitmap: Bitmap,
    iconShape: IconShape,
    onDismissRequest: () -> Unit,
    onConfirm: (Bitmap, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    tintColor: Int? = null,
    showTransparencyToggle: Boolean = false,
    initialUseTransparentIcon: Boolean = true,
    solidBackgroundColor: Color = Color.Black,
    isSaving: Boolean = false,
    onConfirmMatrix: ((Matrix, Boolean) -> Unit)? = null,
) {
    var userScale by remember(bitmap) { mutableFloatStateOf(1f) }
    var rawOffsetX by remember(bitmap) { mutableFloatStateOf(0f) }
    var rawOffsetY by remember(bitmap) { mutableFloatStateOf(0f) }
    var offsetX by remember(bitmap) { mutableFloatStateOf(0f) }
    var offsetY by remember(bitmap) { mutableFloatStateOf(0f) }
    var isSnappedX by remember(bitmap) { mutableStateOf(true) }
    var isSnappedY by remember(bitmap) { mutableStateOf(true) }
    var snapToCenterEnabled by remember(bitmap) { mutableStateOf(true) }
    var activeBoxSizePx by remember { mutableFloatStateOf(0f) }
    var useTransparentIcon by remember(bitmap, showTransparencyToggle, initialUseTransparentIcon) {
        mutableStateOf(if (showTransparencyToggle) initialUseTransparentIcon else false)
    }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val snapThresholdPx = with(density) { 10.dp.toPx() }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .wrapContentHeight(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(id = R.string.crop_icon),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(id = R.string.crop_icon_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(20.dp))

                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    val boxSizeDp = minOf(maxWidth - 16.dp, 280.dp)
                    val boxSizePx = with(density) { boxSizeDp.toPx() }

                    SideEffect {
                        activeBoxSizePx = boxSizePx
                    }

                    val imgW = bitmap.width.toFloat()
                    val imgH = bitmap.height.toFloat()
                    val baseScale = maxOf(boxSizePx / imgW, boxSizePx / imgH)

                    val curScale = baseScale * userScale
                    val dispW = imgW * curScale
                    val dispH = imgH * curScale

                    val scaledComposePath = remember(iconShape, boxSizePx) {
                        val androidPath = iconShape.getMaskPath()
                        val matrix = Matrix().apply {
                            postScale(boxSizePx / 100f, boxSizePx / 100f)
                        }
                        androidPath.transform(matrix)
                        androidPath.asComposePath()
                    }

                    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                    val primaryColor = MaterialTheme.colorScheme.primary
                    val previewColorFilter = remember(tintColor) {
                        tintColor?.let { ColorFilter.tint(Color(it), BlendMode.SrcIn) }
                    }
                    val previewBgColor = if (showTransparencyToggle && useTransparentIcon) {
                        Color.Transparent
                    } else {
                        solidBackgroundColor
                    }
                    val checkerLight = MaterialTheme.colorScheme.surfaceContainerHighest
                    val checkerDark = MaterialTheme.colorScheme.surfaceContainer

                    Box(
                        modifier = Modifier
                            .size(boxSizeDp)
                            .clipToBounds()
                            .background(previewBgColor)
                            .pointerInput(boxSizePx, bitmap, snapToCenterEnabled) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val newScale = (userScale * zoom).coerceIn(0.5f, 5f)
                                    userScale = newScale

                                    val currentDispW = imgW * (baseScale * newScale)
                                    val currentDispH = imgH * (baseScale * newScale)
                                    val allowedOx = abs(currentDispW - boxSizePx) / 2f
                                    val allowedOy = abs(currentDispH - boxSizePx) / 2f

                                    val nextRawX = (rawOffsetX + pan.x).coerceIn(-allowedOx, allowedOx)
                                    val nextRawY = (rawOffsetY + pan.y).coerceIn(-allowedOy, allowedOy)
                                    rawOffsetX = nextRawX
                                    rawOffsetY = nextRawY

                                    val snapX = snapToCenterEnabled && abs(nextRawX) <= snapThresholdPx
                                    val snapY = snapToCenterEnabled && abs(nextRawY) <= snapThresholdPx

                                    if ((snapX && !isSnappedX) || (snapY && !isSnappedY)) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }

                                    isSnappedX = snapX
                                    isSnappedY = snapY
                                    offsetX = if (snapX) 0f else nextRawX
                                    offsetY = if (snapY) 0f else nextRawY
                                }
                            },
                    ) {
                        Canvas(modifier = Modifier.size(boxSizeDp)) {
                            if (showTransparencyToggle && useTransparentIcon) {
                                val cellPx = 12.dp.toPx()
                                val cols = (size.width / cellPx).toInt() + 1
                                val rows = (size.height / cellPx).toInt() + 1
                                for (r in 0 until rows) {
                                    for (c in 0 until cols) {
                                        drawRect(
                                            color = if ((r + c) % 2 == 0) checkerLight else checkerDark,
                                            topLeft = Offset(c * cellPx, r * cellPx),
                                            size = Size(cellPx, cellPx),
                                        )
                                    }
                                }
                            }

                            val imgLeft = (size.width - dispW) / 2f + offsetX
                            val imgTop = (size.height - dispH) / 2f + offsetY

                            // Draw image
                            drawImage(
                                image = imageBitmap,
                                dstOffset = IntOffset(imgLeft.roundToInt(), imgTop.roundToInt()),
                                dstSize = IntSize(dispW.roundToInt(), dispH.roundToInt()),
                                colorFilter = previewColorFilter,
                            )

                            // Scrim outside user-defined icon shape template
                            clipPath(scaledComposePath, clipOp = ClipOp.Difference) {
                                drawRect(Color.Black.copy(alpha = 0.58f))
                            }

                            // X and Y axis alignment grid inside the icon frame
                            val centerX = size.width / 2f
                            val centerY = size.height / 2f
                            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                            val subtleStrokePx = 0.75.dp.toPx()
                            val axisStrokePx = 1.dp.toPx()
                            val snappedStrokePx = 1.75.dp.toPx()
                            val gridColor = Color.White.copy(alpha = 0.22f)
                            val gridShadow = Color.Black.copy(alpha = 0.16f)

                            // Secondary quarter grid lines
                            for (fraction in listOf(0.25f, 0.75f)) {
                                val gx = size.width * fraction
                                val gy = size.height * fraction
                                drawLine(
                                    color = gridShadow,
                                    start = Offset(gx, 0f),
                                    end = Offset(gx, size.height),
                                    strokeWidth = subtleStrokePx + 0.5.dp.toPx(),
                                )
                                drawLine(
                                    color = gridColor,
                                    start = Offset(gx, 0f),
                                    end = Offset(gx, size.height),
                                    strokeWidth = subtleStrokePx,
                                )
                                drawLine(
                                    color = gridShadow,
                                    start = Offset(0f, gy),
                                    end = Offset(size.width, gy),
                                    strokeWidth = subtleStrokePx + 0.5.dp.toPx(),
                                )
                                drawLine(
                                    color = gridColor,
                                    start = Offset(0f, gy),
                                    end = Offset(size.width, gy),
                                    strokeWidth = subtleStrokePx,
                                )
                            }

                            // Vertical Y center axis (highlighted when X offset is snapped to center)
                            val yAxisSnapped = snapToCenterEnabled && isSnappedX
                            drawLine(
                                color = if (yAxisSnapped) primaryColor else Color.White.copy(alpha = 0.45f),
                                start = Offset(centerX, 0f),
                                end = Offset(centerX, size.height),
                                strokeWidth = if (yAxisSnapped) snappedStrokePx else axisStrokePx,
                                pathEffect = if (yAxisSnapped) null else dashEffect,
                            )

                            // Horizontal X center axis (highlighted when Y offset is snapped to center)
                            val xAxisSnapped = snapToCenterEnabled && isSnappedY
                            drawLine(
                                color = if (xAxisSnapped) primaryColor else Color.White.copy(alpha = 0.45f),
                                start = Offset(0f, centerY),
                                end = Offset(size.width, centerY),
                                strokeWidth = if (xAxisSnapped) snappedStrokePx else axisStrokePx,
                                pathEffect = if (xAxisSnapped) null else dashEffect,
                            )

                            if (yAxisSnapped && xAxisSnapped) {
                                drawCircle(
                                    color = primaryColor,
                                    radius = 3.dp.toPx(),
                                    center = Offset(centerX, centerY),
                                )
                            }

                            // User-defined icon shape template outline
                            drawPath(
                                path = scaledComposePath,
                                color = primaryColor,
                                style = Stroke(width = 2.5.dp.toPx()),
                            )

                            // 1:1 square guide border indicating the preserved square boundary
                            drawRect(
                                color = Color.White.copy(alpha = 0.35f),
                                style = Stroke(
                                    width = 1.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f)),
                                ),
                            )
                        }
                    }
                }

                val setSnapEnabled: (Boolean) -> Unit = { enabled ->
                    snapToCenterEnabled = enabled
                    if (enabled) {
                        val snapX = abs(rawOffsetX) <= snapThresholdPx
                        val snapY = abs(rawOffsetY) <= snapThresholdPx
                        isSnappedX = snapX
                        isSnappedY = snapY
                        offsetX = if (snapX) 0f else rawOffsetX
                        offsetY = if (snapY) 0f else rawOffsetY
                    } else {
                        isSnappedX = false
                        isSnappedY = false
                        offsetX = rawOffsetX
                        offsetY = rawOffsetY
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(enabled = !isSaving) {
                            setSnapEnabled(!snapToCenterEnabled)
                        }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(id = R.string.crop_snap_to_center),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(id = R.string.crop_snap_to_center_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = snapToCenterEnabled,
                        enabled = !isSaving,
                        onCheckedChange = setSnapEnabled,
                    )
                }

                if (showTransparencyToggle) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(enabled = !isSaving) {
                                useTransparentIcon = !useTransparentIcon
                            }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(id = R.string.use_transparent_icon),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(id = R.string.use_transparent_icon_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = useTransparentIcon,
                            enabled = !isSaving,
                            onCheckedChange = { useTransparentIcon = it },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))

                // Action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismissRequest) {
                        Text(text = stringResource(id = android.R.string.cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            val boxPx = if (activeBoxSizePx > 0f) activeBoxSizePx else 500f
                            val imgW = bitmap.width.toFloat()
                            val imgH = bitmap.height.toFloat()
                            val baseScale = maxOf(boxPx / imgW, boxPx / imgH)
                            val effectiveScale = baseScale * userScale
                            val dispW = imgW * effectiveScale
                            val dispH = imgH * effectiveScale

                            val imgLeft = (boxPx - dispW) / 2f + offsetX
                            val imgTop = (boxPx - dispH) / 2f + offsetY

                            val ratio = 512f / boxPx
                            val matrix = Matrix().apply {
                                postScale(effectiveScale * ratio, effectiveScale * ratio)
                                postTranslate(imgLeft * ratio, imgTop * ratio)
                            }
                            if (onConfirmMatrix != null) {
                                onConfirmMatrix(matrix, useTransparentIcon)
                                return@Button
                            }

                            val finalSquareBitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                            val cropCanvas = AndroidCanvas(finalSquareBitmap)
                            if (showTransparencyToggle && !useTransparentIcon) {
                                cropCanvas.drawColor(solidBackgroundColor.toArgb())
                            }
                            val cropPaint = AndroidPaint(
                                AndroidPaint.ANTI_ALIAS_FLAG or
                                    AndroidPaint.FILTER_BITMAP_FLAG or
                                    AndroidPaint.DITHER_FLAG,
                            )
                            cropCanvas.drawBitmap(bitmap, matrix, cropPaint)

                            onConfirm(finalSquareBitmap, useTransparentIcon)
                        },
                    ) {
                        Text(text = stringResource(id = R.string.crop_icon_save))
                    }
                }
            }
        }
    }
}
