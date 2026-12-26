package app.lawnchair.icons

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import app.lawnchair.icons.picker.IconEntry
import app.lawnchair.icons.picker.IconType
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class CustomIconCropState(
    val zoom: Float,
    val offsetX: Float,
    val offsetY: Float,
)

data class EditableCustomIcon(
    val file: File,
    val cropState: CustomIconCropState?,
)

object CustomIconStorage {

    private const val TAG = "CustomIconStorage"

    private val backupMutex = Mutex()

    suspend fun <T> withBackupLock(block: suspend () -> T): T = backupMutex.withLock {
        block()
    }

    const val CUSTOM_ICONS_DIR_NAME = "custom_icons"
    const val CUSTOM_ICON_SOURCES_DIR_NAME = "custom_icon_sources"
    const val PACK_PACKAGE_NAME = "app.lawnchair.custom_image"
    const val DEFAULT_OUTPUT_SIZE = 512
    const val MAX_DECODE_DIMENSION = 1536

    // Compensates for AdaptiveIconDrawable's 1.5x layer expansion so the cropped square
    // maps 1:1 to the visible masked viewport.
    private val ADAPTIVE_INSET_FRACTION: Float =
        AdaptiveIconDrawable.getExtraInsetFraction() /
            (1f + 2f * AdaptiveIconDrawable.getExtraInsetFraction())

    fun customIconsDir(context: Context): File = File(context.filesDir, CUSTOM_ICONS_DIR_NAME)

    fun customIconSourcesDir(context: Context): File = File(context.filesDir, CUSTOM_ICON_SOURCES_DIR_NAME)

    fun isValidFileName(fileName: String): Boolean {
        if (fileName.isEmpty() || fileName == "." || fileName == "..") return false
        return !fileName.contains('/') && !fileName.contains('\\') && !fileName.contains('\u0000')
    }

    fun isBackupFileName(fileName: String): Boolean {
        return isValidFileName(fileName) && !fileName.endsWith(".tmp")
    }

    fun resolveFile(context: Context, fileName: String): File? {
        if (!isValidFileName(fileName)) return null
        return File(customIconsDir(context), fileName)
    }

    fun resolveSourceFile(context: Context, fileName: String): File? {
        if (!isValidFileName(fileName)) return null
        return File(customIconSourcesDir(context), fileName)
    }

    fun resolveMetaFile(context: Context, fileName: String): File? {
        if (!isValidFileName(fileName)) return null
        return File(customIconSourcesDir(context), "$fileName.json")
    }

    fun hasIconFile(context: Context, fileName: String): Boolean {
        return resolveFile(context, fileName)?.isFile == true
    }

    fun resolveEditableSource(context: Context, fileName: String): EditableCustomIcon? {
        val sourceFile = resolveSourceFile(context, fileName)?.takeIf { it.isFile }
        if (sourceFile != null) {
            return EditableCustomIcon(
                file = sourceFile,
                cropState = readCropState(context, fileName),
            )
        }
        val iconFile = resolveFile(context, fileName)?.takeIf { it.isFile } ?: return null
        return EditableCustomIcon(
            file = iconFile,
            cropState = null,
        )
    }

    @Throws(IOException::class)
    fun saveBitmap(context: Context, bitmap: Bitmap): String {
        val dir = customIconsDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Failed to create custom icons directory: ${dir.path}")
        }
        val fileName = "${UUID.randomUUID()}.png"
        writeBitmapPng(File(dir, fileName), bitmap)
        return fileName
    }

    @Throws(IOException::class)
    fun saveCustomIcon(
        context: Context,
        sourceBitmap: Bitmap,
        croppedBitmap: Bitmap,
        cropState: CustomIconCropState,
        existingFileName: String? = null,
    ): String {
        val fileName = saveBitmap(context, croppedBitmap)
        try {
            val sourcesDir = customIconSourcesDir(context)
            if (!sourcesDir.exists() && !sourcesDir.mkdirs()) {
                throw IOException("Failed to create custom icon sources directory: ${sourcesDir.path}")
            }
            val targetSource = File(sourcesDir, fileName)
            val existingSource = existingFileName?.let { resolveSourceFile(context, it) }?.takeIf { it.isFile }
            if (existingSource != null) {
                existingSource.copyTo(targetSource, overwrite = true)
            } else {
                writeBitmapPng(targetSource, sourceBitmap)
            }
            writeCropState(context, fileName, cropState)
        } catch (t: Throwable) {
            deleteFile(context, fileName)
            throw t
        }
        return fileName
    }

    @Throws(IOException::class)
    private fun writeBitmapPng(targetFile: File, bitmap: Bitmap) {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            tmpFile.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("Failed to compress custom icon bitmap")
                }
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            targetFile.delete()
            throw t
        }
    }

    @Throws(IOException::class)
    private fun writeCropState(context: Context, fileName: String, cropState: CustomIconCropState) {
        val metaFile = resolveMetaFile(context, fileName)
            ?: throw IOException("Invalid custom icon file name: $fileName")
        val json = JSONObject().apply {
            put("zoom", cropState.zoom.toDouble())
            put("offsetX", cropState.offsetX.toDouble())
            put("offsetY", cropState.offsetY.toDouble())
        }
        metaFile.writeText(json.toString())
    }

    private fun readCropState(context: Context, fileName: String): CustomIconCropState? {
        val metaFile = resolveMetaFile(context, fileName)?.takeIf { it.isFile } ?: return null
        return runCatching {
            val json = JSONObject(metaFile.readText())
            val zoom = json.optDouble("zoom", Double.NaN).toFloat()
            val offsetX = json.optDouble("offsetX", Double.NaN).toFloat()
            val offsetY = json.optDouble("offsetY", Double.NaN).toFloat()
            if (zoom.isFinite() && zoom > 0f && offsetX.isFinite() && offsetY.isFinite()) {
                CustomIconCropState(zoom = zoom, offsetX = offsetX, offsetY = offsetY)
            } else {
                null
            }
        }.getOrNull()
    }

    fun loadDrawable(context: Context, iconEntry: IconEntry): Drawable? {
        if (!iconEntry.type.isCustomImage) return null
        val file = resolveFile(context, iconEntry.name) ?: return null
        if (!file.isFile) return null
        val bitmap = decodeBitmapFromFile(file, maxDimension = DEFAULT_OUTPUT_SIZE) ?: return null
        return createDrawable(context, bitmap, iconEntry.type)
    }

    fun createDrawable(context: Context, bitmap: Bitmap, type: IconType): Drawable {
        return when (type) {
            IconType.CustomImageAdaptive -> {
                val bitmapDrawable = bitmap.toDrawable(context.resources).apply {
                    isFilterBitmap = true
                }
                val backgroundColor = getWrapperBackgroundColor(context, bitmapDrawable)
                val foreground = InsetDrawable(bitmapDrawable, ADAPTIVE_INSET_FRACTION)
                IconPackAdaptiveIconDrawable(
                    background = backgroundColor.toDrawable(),
                    foreground = foreground,
                )
            }

            else -> {
                ExtendedBitmapDrawable(context.resources, bitmap, isFromIconPack = true)
            }
        }
    }

    fun deleteFile(context: Context, fileName: String) {
        val file = resolveFile(context, fileName)
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Failed to delete custom icon file: ${file.path}")
        }
        resolveSourceFile(context, fileName)?.takeIf { it.exists() }?.delete()
        resolveMetaFile(context, fileName)?.takeIf { it.exists() }?.delete()
    }

    fun deleteAll(context: Context) {
        val dir = customIconsDir(context)
        if (dir.exists()) {
            dir.listFiles()?.forEach { it.delete() }
        }
        val sourcesDir = customIconSourcesDir(context)
        if (sourcesDir.exists()) {
            sourcesDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun decodeBitmapFromFile(
        file: File,
        maxDimension: Int = MAX_DECODE_DIMENSION,
    ): Bitmap? {
        if (!file.isFile) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                decodeWithImageDecoder(ImageDecoder.createSource(file), maxDimension)
            }.getOrNull()?.let { return it }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.path, options) ?: return null
        val orientation = try {
            ExifInterface(file.path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val oriented = applyExifOrientation(decoded, orientation)
        if (oriented !== decoded) {
            decoded.recycle()
        }
        val maxCurrent = max(oriented.width, oriented.height)
        val sized = if (maxCurrent > maxDimension) {
            val scale = maxDimension.toFloat() / maxCurrent
            val targetWidth = (oriented.width * scale).toInt().coerceAtLeast(1)
            val targetHeight = (oriented.height * scale).toInt().coerceAtLeast(1)
            val scaled = oriented.scale(targetWidth, targetHeight)
            if (scaled !== oriented) {
                oriented.recycle()
            }
            scaled
        } else {
            oriented
        }
        return ensureSoftwareArgb8888(sized)
    }

    fun decodeBitmapFromUri(
        context: Context,
        uri: Uri,
        maxDimension: Int = MAX_DECODE_DIMENSION,
    ): Bitmap? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeWithImageDecoder(context, uri, maxDimension)?.let { return it }
        }
        return decodeWithBitmapFactory(context, uri, maxDimension)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            decodeWithImageDecoder(source, maxDimension)
        } catch (t: Throwable) {
            Log.w(TAG, "ImageDecoder failed for $uri, falling back to BitmapFactory", t)
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(
        source: ImageDecoder.Source,
        maxDimension: Int,
    ): Bitmap {
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val maxCurrent = max(width, height)
            if (maxCurrent > maxDimension && width > 0 && height > 0) {
                val scale = maxDimension.toFloat() / maxCurrent
                decoder.setTargetSize(
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
        return ensureSoftwareArgb8888(decoded)
    }

    private fun decodeWithBitmapFactory(
        context: Context,
        uri: Uri,
        maxDimension: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val openedBounds = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
                true
            } ?: false
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to read image bounds for $uri", t)
            return null
        }
        if (!openedBounds || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.e(TAG, "Unable to read image bounds for $uri")
            return null
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decoded = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "BitmapFactory failed to decode $uri", t)
            null
        }
        if (decoded == null) {
            Log.e(TAG, "BitmapFactory failed to decode $uri")
            return null
        }

        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val oriented = applyExifOrientation(decoded, orientation)
        if (oriented !== decoded) {
            decoded.recycle()
        }

        val maxCurrent = max(oriented.width, oriented.height)
        val sized = if (maxCurrent > maxDimension) {
            val scale = maxDimension.toFloat() / maxCurrent
            val targetWidth = (oriented.width * scale).toInt().coerceAtLeast(1)
            val targetHeight = (oriented.height * scale).toInt().coerceAtLeast(1)
            val scaled = oriented.scale(targetWidth, targetHeight)
            if (scaled !== oriented) {
                oriented.recycle()
            }
            scaled
        } else {
            oriented
        }

        return ensureSoftwareArgb8888(sized)
    }

    private fun ensureSoftwareArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val converted = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        if (converted != null && converted !== bitmap) {
            bitmap.recycle()
            return converted
        }
        return bitmap
    }

    fun resolveDisplayName(context: Context, uri: Uri, fallback: String): String {
        val displayName = try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        } catch (_: Exception) {
            null
        }
        val cleaned = displayName?.substringBeforeLast('.')?.trim()
        return if (!cleaned.isNullOrEmpty()) cleaned else fallback
    }

    fun hasTransparency(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 64)
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (Color.alpha(bitmap[x, y]) < 250) {
                    return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    fun fillZoomForSize(sourceWidth: Int, sourceHeight: Int): Float {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 1f
        val minDim = min(sourceWidth, sourceHeight).toFloat()
        val maxDim = max(sourceWidth, sourceHeight).toFloat()
        return maxDim / minDim
    }

    fun clampNormalizedOffset(
        sourceWidth: Int,
        sourceHeight: Int,
        zoom: Float,
        offsetX: Float,
        offsetY: Float,
    ): Pair<Float, Float> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 0f to 0f
        val fitScale = min(1f / sourceWidth, 1f / sourceHeight)
        val normWidth = sourceWidth * fitScale * zoom
        val normHeight = sourceHeight * fitScale * zoom
        val maxOffsetX = abs(normWidth - 1f) / 2f
        val maxOffsetY = abs(normHeight - 1f) / 2f
        return offsetX.coerceIn(-maxOffsetX, maxOffsetX) to
            offsetY.coerceIn(-maxOffsetY, maxOffsetY)
    }

    fun renderCroppedBitmap(
        source: Bitmap,
        outputSize: Int = DEFAULT_OUTPUT_SIZE,
        zoom: Float,
        normalizedOffsetX: Float,
        normalizedOffsetY: Float,
    ): Bitmap {
        val output = createBitmap(outputSize, outputSize)
        val canvas = Canvas(output)
        val fitScale = min(
            outputSize.toFloat() / source.width,
            outputSize.toFloat() / source.height,
        )
        val scale = fitScale * zoom
        val matrix = Matrix().apply {
            postTranslate(-source.width / 2f, -source.height / 2f)
            postScale(scale, scale)
            postTranslate(
                outputSize / 2f + normalizedOffsetX * outputSize,
                outputSize / 2f + normalizedOffsetY * outputSize,
            )
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var sampleSize = 1
        val largest = max(width, height)
        while (largest / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)

            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)

            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)

            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }

            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
