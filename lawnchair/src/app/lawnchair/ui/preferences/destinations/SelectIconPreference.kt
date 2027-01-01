package app.lawnchair.ui.preferences.destinations

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lawnchair.data.iconoverride.IconOverrideRepository
import app.lawnchair.findActivity
import app.lawnchair.icons.iconpack.IconPackProvider
import app.lawnchair.icons.iconpack.LocalIconPack
import app.lawnchair.icons.iconpack.LocalVectorGraphic
import app.lawnchair.icons.iconpack.LocalVectorParser
import app.lawnchair.icons.iconpack.VectorTextFormat
import app.lawnchair.icons.picker.IconPickerItem
import app.lawnchair.icons.picker.IconType
import app.lawnchair.preferences2.asState
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.LocalNavController
import app.lawnchair.ui.preferences.LocalPreferenceInteractor
import app.lawnchair.ui.preferences.components.AppItem
import app.lawnchair.ui.preferences.components.CropIconDialog
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.layout.PreferenceLayoutLazyColumn
import app.lawnchair.ui.preferences.components.layout.preferenceGroupItems
import app.lawnchair.ui.preferences.navigation.IconPicker
import app.lawnchair.ui.util.OnResult
import app.lawnchair.util.requireSystemService
import com.android.launcher3.LauncherAppState
import com.android.launcher3.R
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "SelectIconPreference"

@Composable
fun SelectIconPreference(
    componentKey: ComponentKey,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(context)
    val label = remember(componentKey) {
        resolveAppLabel(context.requireSystemService(), componentKey)
    }
    val iconPacks by LocalPreferenceInteractor.current.iconPacks.collectAsStateWithLifecycle()

    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()
    val launcherAppState = LauncherAppState.getInstance(context)
    val model = launcherAppState.model

    val prefs2 = preferenceManager2()
    val currentIconShape by prefs2.iconShape.asState()

    var currentCropSession by remember { mutableStateOf<CropSession?>(null) }
    var nextSessionId by remember { mutableIntStateOf(1) }
    var cropJob by remember { mutableStateOf<Job?>(null) }

    var clipboardVectorFormat by remember { mutableStateOf<VectorTextFormat?>(null) }
    var showVectorSourceDialog by remember { mutableStateOf(false) }

    val readClipboardPlainText: () -> CharSequence? = remember(context) {
        {
            try {
                val cm = context.getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0)?.text
                } else {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    val readClipboardTextForPaste: () -> CharSequence? = remember(context) {
        {
            try {
                val cm = context.getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip
                val item = if (clip != null && clip.itemCount > 0) clip.getItemAt(0) else null
                val directText = item?.text
                if (!directText.isNullOrBlank()) {
                    directText
                } else {
                    val uri = item?.uri
                    if (uri != null) {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val maxBytes = 4 * 1024 * 1024
                            val buf = ByteArray(8192)
                            val out = java.io.ByteArrayOutputStream()
                            var total = 0
                            while (true) {
                                val read = stream.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > maxBytes) return@use null
                                out.write(buf, 0, read)
                            }
                            out.toString(Charsets.UTF_8.name())
                        }
                    } else {
                        null
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    val refreshClipboardVectorStatus: () -> VectorTextFormat? = remember(readClipboardPlainText) {
        {
            val detected = LocalVectorParser.detectVectorTextFormat(readClipboardPlainText())
            clipboardVectorFormat = detected
            detected
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo.isWindowFocused) {
        if (windowInfo.isWindowFocused) {
            refreshClipboardVectorStatus()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshClipboardVectorStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cropJob?.cancel()
            currentCropSession?.cancelAndRecycle()
        }
    }

    val repo = IconOverrideRepository.INSTANCE.get(context)
    OnResult<IconPickerItem> { item ->
        scope.launch {
            repo.setOverride(componentKey, item)
            // Refresh package icons while the model is still loaded; forceReload alone can
            // skip PackageUpdatedTask and leave icon-cache entries that look "fresh".
            // onAppIconChanged is @WorkerThread (blocking ShortcutManager query).
            withContext(Dispatchers.IO) {
                model.onAppIconChanged(componentKey.componentName.packageName, componentKey.user)
            }
            context.findActivity()?.run {
                setResult(Activity.RESULT_OK)
                finish()
            }
        }
    }

    val overrideItem by repo.observeTarget(componentKey).collectAsStateWithLifecycle(initialValue = null)
    val hasOverride = overrideItem != null

    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            cropJob?.cancel()
            currentCropSession?.cancelAndRecycle()
            currentCropSession = null
            cropJob = scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    val bitmap = LocalIconPack.loadBitmapForCropping(context, uri) ?: return@withContext null
                    val isPng = LocalIconPack.isPngUri(context, uri)
                    bitmap to isPng
                }
                if (!isActive) {
                    loaded?.first?.let { if (!it.isRecycled) it.recycle() }
                    return@launch
                }
                if (loaded != null) {
                    val (loadedBitmap, isPng) = loaded
                    currentCropSession = CropSession(
                        id = nextSessionId++,
                        sourceBitmap = loadedBitmap,
                        showTransparencyToggle = isPng,
                        initialUseTransparentIcon = isPng,
                        solidBackgroundColor = Color.Black,
                    )
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.icon_picker_load_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val loadVectorIntoCrop: (suspend () -> LocalVectorGraphic?) -> Unit = { loader ->
        cropJob?.cancel()
        currentCropSession?.cancelAndRecycle()
        currentCropSession = null
        cropJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val graphic = loader() ?: return@withContext null
                val rawPreview = graphic.renderPreviewBitmap(maxDimPx = 1024)
                val (hasTransparency, bgLuminance) = LocalVectorParser.analyzeTransparencyAndBackground(rawPreview)
                val maskPreview = LocalVectorParser.extractVectorMask(
                    rawPreview,
                    knownHasTransparency = hasTransparency,
                    knownBgLuminance = bgLuminance,
                )
                if (maskPreview !== rawPreview && !rawPreview.isRecycled) {
                    rawPreview.recycle()
                }
                val accentColor = LocalIconPack.resolveLauncherAccentColor(context)
                val solidBg = LocalIconPack.resolveVectorSolidBackgroundColor(context)
                LoadedVector(
                    graphic = graphic,
                    previewMask = maskPreview,
                    hasTransparency = hasTransparency,
                    bgLuminance = bgLuminance,
                    accentColor = accentColor,
                    solidBgColor = solidBg,
                )
            }
            if (!isActive) {
                loaded?.close()
                return@launch
            }
            if (loaded != null) {
                currentCropSession = CropSession(
                    id = nextSessionId++,
                    sourceBitmap = loaded.previewMask,
                    vectorGraphic = loaded.graphic,
                    vectorHasTransparency = loaded.hasTransparency,
                    vectorBgLuminance = loaded.bgLuminance,
                    isVectorMask = true,
                    tintColor = loaded.accentColor,
                    showTransparencyToggle = true,
                    initialUseTransparentIcon = true,
                    solidBackgroundColor = Color(loaded.solidBgColor),
                )
            } else {
                Toast.makeText(
                    context,
                    context.getString(R.string.local_vector_load_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val vectorPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            loadVectorIntoCrop { LocalIconPack.loadVectorForCropping(context, uri) }
        }
    }

    val launchVectorFilePicker: () -> Unit = {
        try {
            vectorPickerLauncher.launch(
                arrayOf(
                    "image/svg+xml",
                    "application/postscript",
                    "application/eps",
                    "image/x-eps",
                    "application/pdf",
                    "text/xml",
                    "application/xml",
                    "*/*",
                ),
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch vector picker", t)
        }
    }

    if (showVectorSourceDialog) {
        val detectedFormat = clipboardVectorFormat
        val pasteLabelRes = when (detectedFormat) {
            VectorTextFormat.VECTOR_XML -> R.string.vector_source_paste_vector_xml
            VectorTextFormat.EPS -> R.string.vector_source_paste_eps
            else -> R.string.vector_source_paste_svg
        }
        AlertDialog(
            onDismissRequest = { showVectorSourceDialog = false },
            title = { Text(text = stringResource(id = R.string.vector_source_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            id = if (detectedFormat == VectorTextFormat.SVG) {
                                R.string.select_vector_clipboard_svg_detected
                            } else {
                                R.string.select_vector_clipboard_vector_detected
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            showVectorSourceDialog = false
                            loadVectorIntoCrop {
                                LocalVectorParser.loadFromText(readClipboardTextForPaste())
                            }
                        },
                    ) {
                        Text(text = stringResource(id = pasteLabelRes))
                    }
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            showVectorSourceDialog = false
                            launchVectorFilePicker()
                        },
                    ) {
                        Text(text = stringResource(id = R.string.vector_source_choose_file))
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showVectorSourceDialog = false }) {
                    Text(text = stringResource(id = android.R.string.cancel))
                }
            },
        )
    }

    val openEditOverrideCrop: (IconPickerItem) -> Unit = { currentOverride ->
        cropJob?.cancel()
        currentCropSession?.cancelAndRecycle()
        currentCropSession = null
        cropJob = scope.launch {
            val editSession = withContext(Dispatchers.IO) {
                if (currentOverride.packPackageName == LocalIconPack.PACKAGE_NAME) {
                    val source = LocalIconPack.loadSourceBitmapForEditing(
                        context,
                        currentOverride.drawableName,
                    ) ?: return@withContext null
                    val isVector = LocalIconPack.isVectorIconName(currentOverride.drawableName)
                    val isTransparentName = LocalIconPack.isTransparentIconName(currentOverride.drawableName)
                    val (hasAlpha, _) = LocalVectorParser.analyzeTransparencyAndBackground(source)
                    val showToggle = isVector || isTransparentName || hasAlpha
                    val initialTransparent = isTransparentName
                    val accentColor = if (isVector) LocalIconPack.resolveLauncherAccentColor(context) else null
                    val solidBg = if (isVector) {
                        Color(LocalIconPack.resolveVectorSolidBackgroundColor(context))
                    } else {
                        Color.Black
                    }
                    CropSession(
                        id = nextSessionId++,
                        sourceBitmap = source,
                        isVectorMask = isVector,
                        editingDrawableName = currentOverride.drawableName,
                        tintColor = accentColor,
                        showTransparencyToggle = showToggle,
                        initialUseTransparentIcon = initialTransparent,
                        solidBackgroundColor = solidBg,
                    )
                } else {
                    val iconDpi = context.resources.displayMetrics.densityDpi
                    val drawable = IconPackProvider.INSTANCE.get(context)
                        .getDrawable(currentOverride.toIconEntry(), iconDpi, componentKey.user)
                        ?: return@withContext null
                    val bmp = drawable.toBitmap(width = 512, height = 512, config = Bitmap.Config.ARGB_8888)
                    val (hasAlpha, _) = LocalVectorParser.analyzeTransparencyAndBackground(bmp)
                    CropSession(
                        id = nextSessionId++,
                        sourceBitmap = bmp,
                        isVectorMask = false,
                        tintColor = null,
                        showTransparencyToggle = hasAlpha,
                        initialUseTransparentIcon = hasAlpha,
                        solidBackgroundColor = Color.Black,
                    )
                }
            }
            if (!isActive) {
                editSession?.cancelAndRecycle()
                return@launch
            }
            if (editSession != null) {
                currentCropSession = editSession
            } else {
                Toast.makeText(
                    context,
                    context.getString(R.string.icon_picker_load_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val activeSession = currentCropSession
    if (activeSession != null && !activeSession.isCancelled) {
        val localIconLabel = stringResource(id = R.string.local_icon_label)
        val localVectorLabel = stringResource(id = R.string.local_vector_label)
        val finishWithSavedFile: suspend (String?, Boolean) -> Unit = { fileName, isVector ->
            if (activeSession.isCancelled || currentCropSession !== activeSession) {
                if (fileName != null) {
                    withContext(Dispatchers.IO) {
                        LocalIconPack.deleteIconFiles(context, fileName)
                    }
                }
            } else if (fileName != null) {
                val item = IconPickerItem(
                    packPackageName = LocalIconPack.PACKAGE_NAME,
                    drawableName = fileName,
                    label = if (isVector) localVectorLabel else localIconLabel,
                    type = IconType.Normal,
                )
                repo.setOverride(componentKey, item)
                withContext(Dispatchers.IO) {
                    model.onAppIconChanged(componentKey.componentName.packageName, componentKey.user)
                }
                activeSession.cancelAndRecycle()
                if (currentCropSession === activeSession) {
                    currentCropSession = null
                }
                context.findActivity()?.run {
                    setResult(Activity.RESULT_OK)
                    finish()
                }
            } else {
                activeSession.isSaving = false
                Toast.makeText(
                    context,
                    context.getString(R.string.icon_picker_load_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        CropIconDialog(
            bitmap = activeSession.sourceBitmap,
            iconShape = currentIconShape,
            tintColor = activeSession.tintColor,
            showTransparencyToggle = activeSession.showTransparencyToggle,
            initialUseTransparentIcon = activeSession.initialUseTransparentIcon,
            solidBackgroundColor = activeSession.solidBackgroundColor,
            isSaving = activeSession.isSaving,
            onDismissRequest = {
                cropJob?.cancel()
                activeSession.cancelAndRecycle()
                if (currentCropSession === activeSession) {
                    currentCropSession = null
                }
            },
            onConfirmMatrix = when {
                activeSession.vectorGraphic != null -> {
                    val vectorGraphic = activeSession.vectorGraphic
                    confirmMatrix@{ previewMatrix, useTransparent ->
                        if (activeSession.isCancelled || activeSession.isSaving) {
                            return@confirmMatrix
                        }
                        activeSession.isSaving = true
                        val previewW = activeSession.sourceBitmap.width.toFloat()
                        val previewH = activeSession.sourceBitmap.height.toFloat()
                        val vectorMatrix = Matrix(previewMatrix).apply {
                            preScale(previewW / vectorGraphic.width, previewH / vectorGraphic.height)
                        }
                        cropJob = scope.launch {
                            val fileName = withContext(Dispatchers.IO) {
                                val rendered = try {
                                    vectorGraphic.renderCroppedSquare(512, vectorMatrix)
                                } catch (t: Throwable) {
                                    Log.e(TAG, "Failed to render cropped vector", t)
                                    null
                                } ?: return@withContext null
                                try {
                                    val saved = LocalIconPack.saveVectorMaskBitmap(
                                        context,
                                        rendered,
                                        useTransparent = useTransparent,
                                        knownHasTransparency = activeSession.vectorHasTransparency,
                                        knownBgLuminance = activeSession.vectorBgLuminance,
                                    )
                                    if (saved != null && !activeSession.isCancelled) {
                                        val backupOk = LocalIconPack.saveSourceBitmap(
                                            context,
                                            saved,
                                            activeSession.sourceBitmap,
                                        )
                                        if (!backupOk) {
                                            LocalIconPack.deleteIconFiles(context, saved)
                                            return@withContext null
                                        }
                                    }
                                    saved
                                } finally {
                                    if (!rendered.isRecycled) {
                                        rendered.recycle()
                                    }
                                }
                            }
                            finishWithSavedFile(fileName, true)
                        }
                    }
                }

                activeSession.isVectorMask -> {
                    confirmMask@{ previewMatrix, useTransparent ->
                        if (activeSession.isCancelled || activeSession.isSaving) {
                            return@confirmMask
                        }
                        activeSession.isSaving = true
                        cropJob = scope.launch {
                            val fileName = withContext(Dispatchers.IO) {
                                val cleanMask = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                                try {
                                    val canvas = Canvas(cleanMask)
                                    val paint = Paint(
                                        Paint.ANTI_ALIAS_FLAG or
                                            Paint.FILTER_BITMAP_FLAG or
                                            Paint.DITHER_FLAG,
                                    )
                                    canvas.drawBitmap(activeSession.sourceBitmap, previewMatrix, paint)
                                    val prefix = if (useTransparent) {
                                        LocalIconPack.VECTOR_TRANSPARENT_PREFIX
                                    } else {
                                        LocalIconPack.VECTOR_SOLID_PREFIX
                                    }
                                    val saved = LocalIconPack.saveSquareBitmap(context, cleanMask, filePrefix = prefix)
                                    if (saved != null && !activeSession.isCancelled) {
                                        val prevName = activeSession.editingDrawableName
                                        val backupOk = if (prevName != null) {
                                            LocalIconPack.copySourceBitmap(context, prevName, saved)
                                        } else {
                                            LocalIconPack.saveSourceBitmap(context, saved, activeSession.sourceBitmap)
                                        }
                                        if (!backupOk) {
                                            LocalIconPack.deleteIconFiles(context, saved)
                                            return@withContext null
                                        }
                                    }
                                    saved
                                } finally {
                                    if (!cleanMask.isRecycled) {
                                        cleanMask.recycle()
                                    }
                                }
                            }
                            finishWithSavedFile(fileName, true)
                        }
                    }
                }

                else -> null
            },
            onConfirm = { croppedSquareBitmap, useTransparent ->
                if (activeSession.isCancelled || activeSession.isSaving) {
                    if (!croppedSquareBitmap.isRecycled) {
                        croppedSquareBitmap.recycle()
                    }
                    return@CropIconDialog
                }
                activeSession.isSaving = true
                cropJob = scope.launch {
                    try {
                        val fileName = withContext(Dispatchers.IO) {
                            val prefix = if (activeSession.showTransparencyToggle && useTransparent) {
                                LocalIconPack.IMAGE_TRANSPARENT_PREFIX
                            } else {
                                ""
                            }
                            val saved = LocalIconPack.saveSquareBitmap(
                                context,
                                croppedSquareBitmap,
                                filePrefix = prefix,
                            )
                            if (saved != null && !activeSession.isCancelled) {
                                val prevName = activeSession.editingDrawableName
                                val backupOk = if (prevName != null) {
                                    LocalIconPack.copySourceBitmap(context, prevName, saved)
                                } else {
                                    LocalIconPack.saveSourceBitmap(context, saved, activeSession.sourceBitmap)
                                }
                                if (!backupOk) {
                                    LocalIconPack.deleteIconFiles(context, saved)
                                    return@withContext null
                                }
                            }
                            saved
                        }
                        finishWithSavedFile(fileName, false)
                    } finally {
                        if (!croppedSquareBitmap.isRecycled) {
                            croppedSquareBitmap.recycle()
                        }
                    }
                }
            },
        )
    }

    PreferenceLayoutLazyColumn(
        label = label,
        modifier = modifier,
    ) {
        if (hasOverride) {
            preferenceGroupItems(count = 2, isFirstChild = true) { index ->
                if (index == 0) {
                    ClickablePreference(
                        label = stringResource(id = R.string.icon_picker_reset_to_default),
                        onClick = {
                            scope.launch {
                                repo.deleteOverride(componentKey)
                                withContext(Dispatchers.IO) {
                                    model.onAppIconChanged(
                                        componentKey.componentName.packageName,
                                        componentKey.user,
                                    )
                                }
                                context.findActivity()?.run {
                                    setResult(Activity.RESULT_OK)
                                    finish()
                                }
                            }
                        },
                    )
                } else {
                    ClickablePreference(
                        label = stringResource(id = R.string.icon_picker_crop_and_edit),
                        startWidget = {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_crop_edit),
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        },
                        onClick = {
                            if (currentCropSession?.isSaving == true) return@ClickablePreference
                            val current = overrideItem?.iconPickerItem ?: return@ClickablePreference
                            mMSDLPlayerWrapper.playToken(MSDLToken.TAP_MEDIUM_EMPHASIS)
                            openEditOverrideCrop(current)
                        },
                    )
                }
            }
        }

        preferenceGroupItems(
            count = 2,
            isFirstChild = !hasOverride,
        ) { index ->
            if (index == 0) {
                ClickablePreference(
                    label = stringResource(id = R.string.select_image_from_local_folder),
                    startWidget = {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_select_image_folder),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    },
                    onClick = {
                        if (currentCropSession?.isSaving == true) return@ClickablePreference
                        mMSDLPlayerWrapper.playToken(MSDLToken.TAP_MEDIUM_EMPHASIS)
                        try {
                            imagePickerLauncher.launch("image/*")
                        } catch (t: Throwable) {
                            Log.e(TAG, "Failed to launch image picker", t)
                        }
                    },
                )
            } else {
                ClickablePreference(
                    label = stringResource(id = R.string.select_vector_from_local_folder),
                    subtitle = stringResource(
                        id = when (clipboardVectorFormat) {
                            VectorTextFormat.SVG -> R.string.select_vector_clipboard_svg_detected

                            VectorTextFormat.VECTOR_XML, VectorTextFormat.EPS ->
                                R.string.select_vector_clipboard_vector_detected

                            null -> R.string.select_vector_from_local_folder_description
                        },
                    ),
                    startWidget = {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_select_vector),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    },
                    onClick = {
                        if (currentCropSession?.isSaving == true) return@ClickablePreference
                        mMSDLPlayerWrapper.playToken(MSDLToken.TAP_MEDIUM_EMPHASIS)
                        val detected = refreshClipboardVectorStatus()
                        if (detected != null) {
                            showVectorSourceDialog = true
                        } else {
                            launchVectorFilePicker()
                        }
                    },
                )
            }
        }

        preferenceGroupItems(
            items = iconPacks,
            isFirstChild = false,
            heading = { stringResource(id = R.string.pick_icon_from_label) },
        ) { _, iconPack ->
            AppItem(
                label = iconPack.name,
                icon = remember(iconPack) { iconPack.icon.toBitmap() },
                onClick = {
                    mMSDLPlayerWrapper.playToken(MSDLToken.TAP_MEDIUM_EMPHASIS)
                    if (iconPack.packageName.isEmpty()) {
                        navController.navigate(IconPicker())
                    } else {
                        navController.navigate(IconPicker(iconPack.packageName))
                    }
                },
            )
        }
    }
}

/**
 * Resolves a display label for [componentKey], including work/private profiles.
 *
 * [LauncherApps.resolveActivity] can return null or throw for non-current users; fall back to
 * [LauncherApps.getActivityList] and finally the activity class name.
 */
private fun resolveAppLabel(launcherApps: LauncherApps, componentKey: ComponentKey): String {
    val componentName = componentKey.componentName
    val user = componentKey.user
    try {
        val intent = Intent().setComponent(componentName)
        launcherApps.resolveActivity(intent, user)?.label?.toString()?.let { return it }
    } catch (t: Throwable) {
        Log.w(TAG, "resolveActivity failed for $componentKey", t)
    }
    try {
        val activities = launcherApps.getActivityList(componentName.packageName, user)
        activities
            .firstOrNull { it.componentName == componentName }
            ?.label
            ?.toString()
            ?.let { return it }
        activities
            .firstOrNull()
            ?.label
            ?.toString()
            ?.let { return it }
    } catch (t: Throwable) {
        Log.w(TAG, "getActivityList failed for $componentKey", t)
    }
    return componentName.shortClassName?.trimStart('.') ?: componentName.packageName
}

private class LoadedVector(
    val graphic: LocalVectorGraphic,
    val previewMask: Bitmap,
    val hasTransparency: Boolean,
    val bgLuminance: Float,
    val accentColor: Int,
    val solidBgColor: Int,
) {
    fun close() {
        graphic.close()
        if (!previewMask.isRecycled) {
            previewMask.recycle()
        }
    }
}

private class CropSession(
    val id: Int,
    val sourceBitmap: Bitmap,
    val vectorGraphic: LocalVectorGraphic? = null,
    val vectorHasTransparency: Boolean? = null,
    val vectorBgLuminance: Float? = null,
    val isVectorMask: Boolean = false,
    val editingDrawableName: String? = null,
    val tintColor: Int? = null,
    val showTransparencyToggle: Boolean = false,
    val initialUseTransparentIcon: Boolean = true,
    val solidBackgroundColor: Color = Color.Black,
) {
    var isCancelled: Boolean by mutableStateOf(false)
    var isSaving: Boolean by mutableStateOf(false)

    fun cancelAndRecycle() {
        if (!isCancelled) {
            isCancelled = true
            vectorGraphic?.close()
            if (!sourceBitmap.isRecycled) {
                sourceBitmap.recycle()
            }
        }
    }
}
