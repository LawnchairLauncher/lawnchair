package app.lawnchair.ui.preferences.destinations

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toDrawable
import app.lawnchair.icons.CustomIconCropState
import app.lawnchair.icons.CustomIconStorage
import app.lawnchair.icons.getWrapperBackgroundColor
import app.lawnchair.icons.picker.IconPickerItem
import app.lawnchair.icons.picker.IconType
import app.lawnchair.icons.shape.IconShape
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import app.lawnchair.ui.preferences.components.controls.playScaledSliderHaptic
import app.lawnchair.ui.preferences.components.layout.BottomSpacer
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceLayout
import app.lawnchair.ui.preferences.components.layout.PreferenceTemplate
import app.lawnchair.ui.util.resultSender
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MIN_ZOOM = 0.5f
private const val PREVIEW_BG_SAMPLE_SIZE = 128
private const val PREVIEW_BG_DEBOUNCE_MS = 100L

private enum class ZoomSliderThreshold {
    START,
    END,
}

private data class LoadedImageState(
    val bitmap: Bitmap,
    val label: String,
    val hasTransparency: Boolean,
    val adaptiveBackgroundColor: Color,
    val fillZoom: Float,
    val savedCropState: CustomIconCropState?,
)

@Composable
fun CustomIconCropPreference(
    imageUri: Uri?,
    modifier: Modifier = Modifier,
    existingFileName: String? = null,
    initialMaskToShape: Boolean? = null,
    initialLabel: String? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(context)
    val scope = rememberCoroutineScope()
    val sendResult = resultSender<IconPickerItem>()
    val iconShape = preferenceManager2().iconShape.getAdapter().state.value

    val loadKey = existingFileName ?: imageUri?.toString()
    var loadedState by remember(loadKey) { mutableStateOf<LoadedImageState?>(null) }
    var loadFailed by remember(loadKey) { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    var zoom by rememberSaveable(loadKey) { mutableFloatStateOf(1f) }
    var offsetX by rememberSaveable(loadKey) { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable(loadKey) { mutableFloatStateOf(0f) }
    var maskToShape by rememberSaveable(loadKey) { mutableStateOf(initialMaskToShape ?: true) }
    var cropInitialized by rememberSaveable(loadKey) { mutableStateOf(false) }

    val fallbackLabel = stringResource(id = R.string.custom_image_label)

    LaunchedEffect(loadKey) {
        loadFailed = false
        loadedState = null
        val draftInitialized = cropInitialized
        val draftZoom = zoom
        val draftOffsetX = offsetX
        val draftOffsetY = offsetY
        val loaded = withContext(Dispatchers.IO) {
            val editable = existingFileName?.let {
                CustomIconStorage.resolveEditableSource(context, it)
            }
            val bitmap = when {
                editable != null -> CustomIconStorage.decodeBitmapFromFile(editable.file)
                imageUri != null -> CustomIconStorage.decodeBitmapFromUri(context, imageUri)
                else -> null
            } ?: return@withContext null
            val hasTransparency = CustomIconStorage.hasTransparency(bitmap)
            val label = initialLabel?.takeIf { it.isNotBlank() }
                ?: imageUri?.let { CustomIconStorage.resolveDisplayName(context, it, fallbackLabel) }
                ?: fallbackLabel
            val fillZoom = CustomIconStorage.fillZoomForSize(bitmap.width, bitmap.height)
            val maxZoomForImage = max(5f, fillZoom * 3f)
            val initialCrop = when {
                draftInitialized -> {
                    val clampedZoom = draftZoom.coerceIn(MIN_ZOOM, maxZoomForImage)
                    val (clampedX, clampedY) = CustomIconStorage.clampNormalizedOffset(
                        sourceWidth = bitmap.width,
                        sourceHeight = bitmap.height,
                        zoom = clampedZoom,
                        offsetX = draftOffsetX,
                        offsetY = draftOffsetY,
                    )
                    CustomIconCropState(clampedZoom, clampedX, clampedY)
                }

                editable?.cropState != null -> {
                    val savedCrop = editable.cropState
                    val restoredZoom = savedCrop.zoom.coerceIn(MIN_ZOOM, maxZoomForImage)
                    val (clampedX, clampedY) = CustomIconStorage.clampNormalizedOffset(
                        sourceWidth = bitmap.width,
                        sourceHeight = bitmap.height,
                        zoom = restoredZoom,
                        offsetX = savedCrop.offsetX,
                        offsetY = savedCrop.offsetY,
                    )
                    CustomIconCropState(restoredZoom, clampedX, clampedY)
                }

                existingFileName != null -> CustomIconCropState(1f, 0f, 0f)

                else -> CustomIconCropState(
                    zoom = if (hasTransparency) 1f else fillZoom,
                    offsetX = 0f,
                    offsetY = 0f,
                )
            }
            val sampleCrop = CustomIconStorage.renderCroppedBitmap(
                source = bitmap,
                outputSize = PREVIEW_BG_SAMPLE_SIZE,
                zoom = initialCrop.zoom,
                normalizedOffsetX = initialCrop.offsetX,
                normalizedOffsetY = initialCrop.offsetY,
            )
            val bgColorInt = try {
                getWrapperBackgroundColor(
                    context,
                    sampleCrop.toDrawable(resources),
                )
            } finally {
                sampleCrop.recycle()
            }
            LoadedImageState(
                bitmap = bitmap,
                label = label,
                hasTransparency = hasTransparency,
                adaptiveBackgroundColor = Color(bgColorInt),
                fillZoom = fillZoom,
                savedCropState = initialCrop,
            )
        }
        if (loaded == null) {
            loadFailed = true
        } else {
            val resolvedCrop = loaded.savedCropState
            if (!cropInitialized) {
                maskToShape = initialMaskToShape ?: !loaded.hasTransparency
                if (resolvedCrop != null) {
                    zoom = resolvedCrop.zoom
                    offsetX = resolvedCrop.offsetX
                    offsetY = resolvedCrop.offsetY
                }
                cropInitialized = true
            } else if (resolvedCrop != null) {
                zoom = resolvedCrop.zoom
                offsetX = resolvedCrop.offsetX
                offsetY = resolvedCrop.offsetY
            }
            loadedState = loaded
        }
    }

    val state = loadedState
    var adaptiveBackgroundColor by remember(state) {
        mutableStateOf(state?.adaptiveBackgroundColor ?: Color.White)
    }
    LaunchedEffect(state, maskToShape, zoom, offsetX, offsetY) {
        val current = state ?: return@LaunchedEffect
        if (!maskToShape) return@LaunchedEffect
        delay(PREVIEW_BG_DEBOUNCE_MS)
        val updatedColor = withContext(Dispatchers.Default) {
            val sample = CustomIconStorage.renderCroppedBitmap(
                source = current.bitmap,
                outputSize = PREVIEW_BG_SAMPLE_SIZE,
                zoom = zoom,
                normalizedOffsetX = offsetX,
                normalizedOffsetY = offsetY,
            )
            try {
                Color(getWrapperBackgroundColor(context, sample.toDrawable(resources)))
            } finally {
                sample.recycle()
            }
        }
        adaptiveBackgroundColor = updatedColor
    }
    val maxZoom = remember(state) {
        if (state == null) 5f else max(5f, state.fillZoom * 3f)
    }

    PreferenceLayout(
        label = stringResource(id = R.string.custom_icon_crop_title),
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        bottomBar = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
            ) {
                Button(
                    enabled = state != null && !isSaving,
                    onClick = {
                        val current = state ?: return@Button
                        val cropSnapshot = CustomIconCropState(
                            zoom = zoom,
                            offsetX = offsetX,
                            offsetY = offsetY,
                        )
                        val maskSnapshot = maskToShape
                        isSaving = true
                        scope.launch {
                            val savedFileName = AtomicReference<String?>(null)
                            try {
                                val fileName = withContext(Dispatchers.IO) {
                                    val cropped = CustomIconStorage.renderCroppedBitmap(
                                        source = current.bitmap,
                                        zoom = cropSnapshot.zoom,
                                        normalizedOffsetX = cropSnapshot.offsetX,
                                        normalizedOffsetY = cropSnapshot.offsetY,
                                    )
                                    try {
                                        CustomIconStorage.withBackupLock {
                                            CustomIconStorage.saveCustomIcon(
                                                context = context,
                                                sourceBitmap = current.bitmap,
                                                croppedBitmap = cropped,
                                                cropState = cropSnapshot,
                                                existingFileName = existingFileName,
                                            ).also { savedFileName.set(it) }
                                        }
                                    } finally {
                                        cropped.recycle()
                                    }
                                }
                                val item = IconPickerItem(
                                    packPackageName = CustomIconStorage.PACK_PACKAGE_NAME,
                                    drawableName = fileName,
                                    label = current.label,
                                    type = if (maskSnapshot) {
                                        IconType.CustomImageAdaptive
                                    } else {
                                        IconType.CustomImage
                                    },
                                )
                                savedFileName.set(null)
                                sendResult(item)
                            } catch (e: CancellationException) {
                                savedFileName.getAndSet(null)?.let { orphaned ->
                                    withContext(Dispatchers.IO + NonCancellable) {
                                        CustomIconStorage.withBackupLock {
                                            CustomIconStorage.deleteFile(context, orphaned)
                                        }
                                    }
                                }
                                throw e
                            } catch (_: Throwable) {
                                savedFileName.getAndSet(null)?.let { orphaned ->
                                    withContext(Dispatchers.IO + NonCancellable) {
                                        CustomIconStorage.withBackupLock {
                                            CustomIconStorage.deleteFile(context, orphaned)
                                        }
                                    }
                                }
                                isSaving = false
                                Toast.makeText(
                                    context,
                                    R.string.custom_icon_save_failed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(all = 16.dp),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(text = stringResource(id = R.string.action_apply))
                }
                BottomSpacer()
            }
        },
    ) {
        when {
            loadFailed -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(id = R.string.custom_icon_load_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }

            state == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            else -> {
                Spacer(modifier = Modifier.height(8.dp))
                CustomIconCropViewport(
                    bitmap = state.bitmap,
                    iconShape = iconShape,
                    maskToShape = maskToShape,
                    adaptiveBackgroundColor = adaptiveBackgroundColor,
                    zoom = zoom,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    onTransform = { zoomChange, panXFraction, panYFraction ->
                        val newZoom = (zoom * zoomChange).coerceIn(MIN_ZOOM, maxZoom)
                        val (clampedX, clampedY) = CustomIconStorage.clampNormalizedOffset(
                            sourceWidth = state.bitmap.width,
                            sourceHeight = state.bitmap.height,
                            zoom = newZoom,
                            offsetX = offsetX + panXFraction,
                            offsetY = offsetY + panYFraction,
                        )
                        zoom = newZoom
                        offsetX = clampedX
                        offsetY = clampedY
                    },
                    modifier = Modifier
                        .padding(horizontal = 32.dp)
                        .widthIn(max = 280.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f),
                )

                Spacer(modifier = Modifier.height(12.dp))

                PreferenceGroup {
                    PreferenceTemplate(
                        title = { Text(text = stringResource(id = R.string.preview_label)) },
                        startWidget = {
                            CustomIconMiniPreview(
                                bitmap = state.bitmap,
                                iconShape = iconShape,
                                maskToShape = maskToShape,
                                adaptiveBackgroundColor = adaptiveBackgroundColor,
                                zoom = zoom,
                                offsetX = offsetX,
                                offsetY = offsetY,
                                modifier = Modifier.size(48.dp),
                            )
                        },
                        endWidget = {
                            IconButton(
                                onClick = {
                                    mMSDLPlayerWrapper.playToken(MSDLToken.TAP_MEDIUM_EMPHASIS)
                                    zoom = if (maskToShape && !state.hasTransparency) {
                                        state.fillZoom
                                    } else {
                                        1f
                                    }
                                    offsetX = 0f
                                    offsetY = 0f
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = stringResource(id = R.string.action_reset),
                                )
                            }
                        },
                    )
                    var thresholdReached by remember { mutableStateOf<ZoomSliderThreshold?>(null) }
                    PreferenceTemplate(
                        title = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(id = R.string.custom_icon_zoom_label),
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                )
                                CompositionLocalProvider(
                                    LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                                    LocalTextStyle provides MaterialTheme.typography.bodyLarge,
                                ) {
                                    Text(
                                        text = stringResource(
                                            id = R.string.n_percent,
                                            (zoom * 100).roundToInt(),
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                        description = {
                            Slider(
                                value = zoom,
                                onValueChange = { newZoom ->
                                    val threshold = when {
                                        newZoom <= MIN_ZOOM -> ZoomSliderThreshold.START
                                        newZoom >= maxZoom -> ZoomSliderThreshold.END
                                        else -> null
                                    }
                                    if (threshold != null) {
                                        if (threshold != thresholdReached) {
                                            thresholdReached = threshold
                                            mMSDLPlayerWrapper.playToken(
                                                MSDLToken.DRAG_THRESHOLD_INDICATOR_LIMIT,
                                            )
                                        }
                                    } else {
                                        thresholdReached = null
                                        val range = maxZoom - MIN_ZOOM
                                        val scale = if (range == 0f) {
                                            1f
                                        } else {
                                            ((newZoom - MIN_ZOOM) / range).coerceIn(0f, 1f)
                                        }
                                        if (Utilities.ATLEAST_S) {
                                            playScaledSliderHaptic(
                                                mMSDLPlayerWrapper,
                                                MSDLToken.DRAG_INDICATOR_CONTINUOUS,
                                                scale,
                                            )
                                        } else {
                                            mMSDLPlayerWrapper.playToken(
                                                MSDLToken.DRAG_INDICATOR_CONTINUOUS,
                                            )
                                        }
                                    }
                                    val (clampedX, clampedY) = CustomIconStorage.clampNormalizedOffset(
                                        sourceWidth = state.bitmap.width,
                                        sourceHeight = state.bitmap.height,
                                        zoom = newZoom,
                                        offsetX = offsetX,
                                        offsetY = offsetY,
                                    )
                                    zoom = newZoom
                                    offsetX = clampedX
                                    offsetY = clampedY
                                },
                                valueRange = MIN_ZOOM..maxZoom,
                                modifier = Modifier
                                    .padding(top = 2.dp, bottom = 8.dp)
                                    .height(24.dp),
                            )
                        },
                    )
                    SwitchPreference(
                        checked = maskToShape,
                        onCheckedChange = { maskToShape = it },
                        label = stringResource(id = R.string.custom_icon_apply_shape),
                        description = stringResource(id = R.string.custom_icon_apply_shape_description),
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomIconCropViewport(
    bitmap: Bitmap,
    iconShape: IconShape,
    maskToShape: Boolean,
    adaptiveBackgroundColor: Color,
    zoom: Float,
    offsetX: Float,
    offsetY: Float,
    onTransform: (zoomChange: Float, panXFraction: Float, panYFraction: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val maskPath = remember(iconShape) { iconShape.getMaskPath().asComposePath() }
    val outlineColor = MaterialTheme.colorScheme.primary
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val bitmapPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    }
    val drawMatrix = remember { Matrix() }
    val currentOnTransform by rememberUpdatedState(onTransform)
    var viewportSizePx by remember { mutableFloatStateOf(1f) }

    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, borderColor, MaterialTheme.shapes.large)
            .onSizeChanged { size ->
                viewportSizePx = max(1, min(size.width, size.height)).toFloat()
            }
            .pointerInput(bitmap) {
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    currentOnTransform(
                        gestureZoom,
                        pan.x / viewportSizePx,
                        pan.y / viewportSizePx,
                    )
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCheckerboard(cellSizePx = 12.dp.toPx())
            if (maskToShape) {
                drawScaledMaskPath(maskPath) {
                    drawPath(path = maskPath, color = adaptiveBackgroundColor)
                }
            }
            drawTransformedBitmap(
                bitmap = bitmap,
                zoom = zoom,
                normalizedOffsetX = offsetX,
                normalizedOffsetY = offsetY,
                matrix = drawMatrix,
                paint = bitmapPaint,
            )
        }

        if (maskToShape) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
            ) {
                drawRect(color = Color.Black.copy(alpha = 0.55f))
                drawScaledMaskPath(maskPath) {
                    drawPath(
                        path = maskPath,
                        color = Color.Transparent,
                        blendMode = BlendMode.Clear,
                    )
                }
                drawScaledMaskPath(maskPath) { scaleFactor ->
                    drawPath(
                        path = maskPath,
                        color = outlineColor,
                        style = Stroke(width = 2.dp.toPx() / scaleFactor),
                    )
                }
            }
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val guideColor = Color.White.copy(alpha = 0.35f)
                val stroke = 1.dp.toPx()
                for (i in 1..2) {
                    val x = size.width * i / 3f
                    val y = size.height * i / 3f
                    drawLine(guideColor, Offset(x, 0f), Offset(x, size.height), stroke)
                    drawLine(guideColor, Offset(0f, y), Offset(size.width, y), stroke)
                }
            }
        }
    }
}

@Composable
private fun CustomIconMiniPreview(
    bitmap: Bitmap,
    iconShape: IconShape,
    maskToShape: Boolean,
    adaptiveBackgroundColor: Color,
    zoom: Float,
    offsetX: Float,
    offsetY: Float,
    modifier: Modifier = Modifier,
) {
    val androidMaskPath = remember(iconShape) { iconShape.getMaskPath() }
    val bitmapPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    }
    val drawMatrix = remember { Matrix() }

    Box(
        modifier = modifier.drawWithCache {
            val scaledMask = if (maskToShape) {
                scalePathToCanvas(androidMaskPath, size)
            } else {
                null
            }
            onDrawBehind {
                if (scaledMask != null) {
                    clipPath(scaledMask) {
                        drawRect(color = adaptiveBackgroundColor)
                        drawTransformedBitmap(
                            bitmap = bitmap,
                            zoom = zoom,
                            normalizedOffsetX = offsetX,
                            normalizedOffsetY = offsetY,
                            matrix = drawMatrix,
                            paint = bitmapPaint,
                        )
                    }
                } else {
                    drawTransformedBitmap(
                        bitmap = bitmap,
                        zoom = zoom,
                        normalizedOffsetX = offsetX,
                        normalizedOffsetY = offsetY,
                        matrix = drawMatrix,
                        paint = bitmapPaint,
                    )
                }
            }
        },
    )
}

private fun DrawScope.drawCheckerboard(cellSizePx: Float) {
    val light = Color(0xFFE0E0E0)
    val dark = Color(0xFFBDBDBD)
    val cols = (size.width / cellSizePx).toInt() + 1
    val rows = (size.height / cellSizePx).toInt() + 1
    for (row in 0 until rows) {
        for (col in 0 until cols) {
            drawRect(
                color = if ((row + col) % 2 == 0) light else dark,
                topLeft = Offset(col * cellSizePx, row * cellSizePx),
                size = Size(cellSizePx, cellSizePx),
            )
        }
    }
}

private fun DrawScope.drawTransformedBitmap(
    bitmap: Bitmap,
    zoom: Float,
    normalizedOffsetX: Float,
    normalizedOffsetY: Float,
    matrix: Matrix,
    paint: Paint,
) {
    val viewportSize = min(size.width, size.height)
    val fitScale = min(
        viewportSize / bitmap.width.toFloat(),
        viewportSize / bitmap.height.toFloat(),
    )
    val scale = fitScale * zoom
    matrix.reset()
    matrix.postTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
    matrix.postScale(scale, scale)
    matrix.postTranslate(
        size.width / 2f + normalizedOffsetX * viewportSize,
        size.height / 2f + normalizedOffsetY * viewportSize,
    )
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawBitmap(bitmap, matrix, paint)
    }
}

private fun DrawScope.drawScaledMaskPath(
    maskPath: Path,
    block: DrawScope.(scaleFactor: Float) -> Unit,
) {
    val pathBounds = maskPath.getBounds()
    if (pathBounds.width <= 0f || pathBounds.height <= 0f) return
    val fitScale = min(size.width / pathBounds.width, size.height / pathBounds.height)
    if (fitScale <= 0f) return
    val offsetX = (size.width - pathBounds.width * fitScale) / 2f - pathBounds.left * fitScale
    val offsetY = (size.height - pathBounds.height * fitScale) / 2f - pathBounds.top * fitScale
    translate(left = offsetX, top = offsetY) {
        scale(scaleX = fitScale, scaleY = fitScale, pivot = Offset.Zero) {
            block(fitScale)
        }
    }
}

private fun scalePathToCanvas(androidMaskPath: android.graphics.Path, size: Size): Path {
    val bounds = RectF()
    androidMaskPath.computeBounds(bounds, true)
    if (bounds.width() <= 0f || bounds.height() <= 0f) return androidMaskPath.asComposePath()
    val fitScale = min(size.width / bounds.width(), size.height / bounds.height())
    val offsetX = (size.width - bounds.width() * fitScale) / 2f - bounds.left * fitScale
    val offsetY = (size.height - bounds.height() * fitScale) / 2f - bounds.top * fitScale
    val matrix = Matrix().apply {
        setScale(fitScale, fitScale)
        postTranslate(offsetX, offsetY)
    }
    val transformed = android.graphics.Path(androidMaskPath).apply {
        transform(matrix)
    }
    return transformed.asComposePath()
}
