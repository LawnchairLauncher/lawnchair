package app.lawnchair.icons.iconpack

import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import app.lawnchair.icons.ClockMetadata
import app.lawnchair.icons.ExtendedBitmapDrawable
import app.lawnchair.icons.LocalAdaptiveIconDrawable
import app.lawnchair.icons.picker.IconEntry
import app.lawnchair.icons.picker.IconPickerCategory
import app.lawnchair.theme.ThemeProvider
import app.lawnchair.theme.UiColorMode
import app.lawnchair.theme.color.tokens.ColorTokens
import com.android.launcher3.R
import com.android.launcher3.icons.mono.ThemedIconDrawable
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class LocalIconPack(context: Context) : IconPack(context, PACKAGE_NAME) {

    override val label: String
        get() = context.getString(R.string.select_image_from_local_folder)

    init {
        startLoad()
    }

    override fun loadInternal() {
        // No metadata file to parse; icons are loaded dynamically from filesDir
    }

    override fun getIcon(componentName: ComponentName): IconEntry? = null

    override fun getCalendar(componentName: ComponentName): IconEntry? = null

    override fun getClock(entry: IconEntry): ClockMetadata? = null

    override fun getCalendars(): MutableSet<ComponentName> = mutableSetOf()

    override fun getClocks(): MutableSet<ComponentName> = mutableSetOf()

    override fun getIcon(iconEntry: IconEntry, iconDpi: Int): Drawable? {
        val file = resolveCustomIconFile(context, iconEntry.name) ?: return null
        if (!file.exists()) return null
        return try {
            val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            val isVector = isVectorIconName(iconEntry.name)
            val isTransparent = isTransparentIconName(iconEntry.name)
            val bitmap = if (isVector) {
                val accentColor = resolveLauncherAccentColor(context)
                val tinted = LocalVectorParser.applyAccentTint(decoded, accentColor)
                if (tinted !== decoded && !decoded.isRecycled) {
                    decoded.recycle()
                }
                if (!isTransparent) {
                    val bgColor = resolveVectorSolidBackgroundColor(context)
                    val composited = Bitmap.createBitmap(tinted.width, tinted.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(composited)
                    canvas.drawColor(bgColor)
                    canvas.drawBitmap(tinted, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    if (!tinted.isRecycled) {
                        tinted.recycle()
                    }
                    composited
                } else {
                    tinted
                }
            } else {
                decoded
            }
            if (isTransparent) {
                ExtendedBitmapDrawable(context.resources, bitmap, isFromIconPack = true)
            } else {
                LocalAdaptiveIconDrawable(context, bitmap)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to decode local icon from ${file.absolutePath}", t)
            null
        }
    }

    override fun getAllIcons(): Flow<List<IconPickerCategory>> = emptyFlow()

    companion object {
        const val PACKAGE_NAME = "#local#"
        const val CUSTOM_ICONS_DIR = "custom_icons"
        const val VECTOR_ICON_PREFIX = "vec_"
        const val VECTOR_TRANSPARENT_PREFIX = "vec_t_"
        const val VECTOR_SOLID_PREFIX = "vec_s_"
        const val IMAGE_TRANSPARENT_PREFIX = "img_t_"
        const val SOURCE_PREFIX = "src_"
        private const val TAG = "LocalIconPack"

        fun isVectorIconName(name: String): Boolean = name.startsWith(VECTOR_ICON_PREFIX)

        fun isTransparentIconName(name: String): Boolean {
            return name.startsWith(VECTOR_TRANSPARENT_PREFIX) ||
                name.startsWith(IMAGE_TRANSPARENT_PREFIX) ||
                (name.startsWith(VECTOR_ICON_PREFIX) && !name.startsWith(VECTOR_SOLID_PREFIX))
        }

        fun isSafeCustomIconFileName(name: String): Boolean {
            return name.isNotBlank() &&
                name != "." &&
                name != ".." &&
                !name.contains('/') &&
                !name.contains('\\') &&
                !name.contains('\u0000')
        }

        private fun resolveCustomIconFile(
            context: Context,
            name: String,
            createDir: Boolean = false,
        ): File? {
            if (!isSafeCustomIconFileName(name)) return null
            val customIconsDir = File(context.filesDir, CUSTOM_ICONS_DIR)
            if (createDir) {
                customIconsDir.mkdirs()
            }
            return try {
                val canonicalDir = customIconsDir.canonicalFile
                val candidate = File(customIconsDir, name).canonicalFile
                if (candidate.parentFile == canonicalDir) candidate else null
            } catch (_: Throwable) {
                null
            }
        }

        fun deleteIconFiles(context: Context, drawableName: String): Boolean {
            val iconFile = resolveCustomIconFile(context, drawableName) ?: return false
            val srcFile = resolveCustomIconFile(context, "$SOURCE_PREFIX$drawableName") ?: return false
            val iconDeleted = !iconFile.exists() || iconFile.delete()
            val srcDeleted = !srcFile.exists() || srcFile.delete()
            return iconDeleted && srcDeleted
        }

        fun loadSourceBitmapForEditing(context: Context, drawableName: String): Bitmap? {
            return try {
                val srcFile = resolveCustomIconFile(context, "$SOURCE_PREFIX$drawableName")
                if (srcFile != null && srcFile.exists()) {
                    BitmapFactory.decodeFile(srcFile.absolutePath)?.let { return it }
                }
                val iconFile = resolveCustomIconFile(context, drawableName) ?: return null
                if (!iconFile.exists()) return null
                BitmapFactory.decodeFile(iconFile.absolutePath)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to decode source bitmap for $drawableName", t)
                null
            }
        }

        fun saveSourceBitmap(context: Context, targetFileName: String, sourceBitmap: Bitmap): Boolean {
            val srcFile = resolveCustomIconFile(
                context,
                "$SOURCE_PREFIX$targetFileName",
                createDir = true,
            ) ?: return false
            return try {
                var success = false
                FileOutputStream(srcFile).use { out ->
                    success = sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (!success) {
                    srcFile.delete()
                }
                success && srcFile.exists()
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to save source bitmap for $targetFileName", t)
                srcFile.delete()
                false
            }
        }

        fun copySourceBitmap(context: Context, fromDrawableName: String, toDrawableName: String): Boolean {
            val dest = resolveCustomIconFile(
                context,
                "$SOURCE_PREFIX$toDrawableName",
                createDir = true,
            ) ?: return false
            return try {
                val fromSrc = resolveCustomIconFile(context, "$SOURCE_PREFIX$fromDrawableName")
                val fallback = resolveCustomIconFile(context, fromDrawableName)
                val source = when {
                    fromSrc != null && fromSrc.exists() && fromSrc.canRead() -> fromSrc
                    fallback != null && fallback.exists() && fallback.canRead() -> fallback
                    else -> return false
                }
                source.copyTo(dest, overwrite = true)
                dest.exists() && dest.length() > 0L
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to copy source bitmap from $fromDrawableName to $toDrawableName", t)
                dest.delete()
                false
            }
        }

        fun isPngUri(context: Context, uri: Uri): Boolean {
            return try {
                val mime = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT)
                if (mime == "image/png" || mime == "image/x-png") return true
                val name = context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment
                if (name?.lowercase(Locale.ROOT)?.endsWith(".png") == true) return true
                // Fall back to PNG magic bytes header.
                val header = ByteArray(8)
                val read = context.contentResolver.openInputStream(uri)?.use { it.read(header) } ?: 0
                read == 8 &&
                    header[0] == 0x89.toByte() &&
                    header[1] == 0x50.toByte() &&
                    header[2] == 0x4E.toByte() &&
                    header[3] == 0x47.toByte() &&
                    header[4] == 0x0D.toByte() &&
                    header[5] == 0x0A.toByte() &&
                    header[6] == 0x1A.toByte() &&
                    header[7] == 0x0A.toByte()
            } catch (_: Throwable) {
                false
            }
        }

        fun resolveLauncherAccentColor(context: Context): Int {
            val themeProvider = ThemeProvider.INSTANCE.get(context)
            val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val uiColorMode = if (isDark) UiColorMode.Dark else UiColorMode.Light
            return ColorTokens.ColorAccent.resolveColor(context, themeProvider.colorScheme, uiColorMode)
        }

        fun resolveVectorSolidBackgroundColor(context: Context): Int {
            return try {
                ThemedIconDrawable.getColors(context)[0]
            } catch (_: Throwable) {
                val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                if (isDark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }

        fun loadVectorForCropping(context: Context, uri: Uri): LocalVectorGraphic? {
            return LocalVectorParser.load(context, uri)
        }

        fun saveVectorMaskBitmap(
            context: Context,
            bitmap: Bitmap,
            useTransparent: Boolean = true,
            knownHasTransparency: Boolean? = null,
            knownBgLuminance: Float? = null,
        ): String? {
            val maskBitmap = LocalVectorParser.extractVectorMask(
                bitmap,
                knownHasTransparency = knownHasTransparency,
                knownBgLuminance = knownBgLuminance,
            )
            val prefix = if (useTransparent) VECTOR_TRANSPARENT_PREFIX else VECTOR_SOLID_PREFIX
            return try {
                saveSquareBitmap(context, maskBitmap, filePrefix = prefix)
            } finally {
                if (!maskBitmap.isRecycled) {
                    maskBitmap.recycle()
                }
            }
        }

        fun loadBitmapForCropping(context: Context, uri: Uri): Bitmap? {
            return try {
                val bitmap = decodeSampledBitmap(context, uri, 1280, 1280) ?: return null
                val orientedBitmap = applyExifOrientation(context, uri, bitmap)
                if (orientedBitmap != bitmap) {
                    bitmap.recycle()
                }
                orientedBitmap
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load bitmap for cropping from $uri", t)
                null
            }
        }

        fun saveSquareBitmap(
            context: Context,
            bitmap: Bitmap,
            filePrefix: String = "",
        ): String? {
            return try {
                val finalBitmap = if (bitmap.width != 512 || bitmap.height != 512) {
                    Bitmap.createScaledBitmap(bitmap, 512, 512, true)
                } else {
                    bitmap
                }
                val customIconsDir = File(context.filesDir, CUSTOM_ICONS_DIR).apply { mkdirs() }
                val fileName = "$filePrefix${UUID.randomUUID()}.png"
                val file = File(customIconsDir, fileName)
                var success = false
                FileOutputStream(file).use { out ->
                    success = finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (finalBitmap != bitmap) {
                    finalBitmap.recycle()
                }
                if (!success) {
                    file.delete()
                    return null
                }
                fileName
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to save square bitmap", t)
                null
            }
        }

        fun saveLocalIcon(context: Context, uri: Uri): String? {
            return try {
                val bitmap = decodeSampledBitmap(context, uri, 512, 512) ?: return null
                val orientedBitmap = applyExifOrientation(context, uri, bitmap)
                val squareBitmap = centerCropToSquare(orientedBitmap)
                val customIconsDir = File(context.filesDir, CUSTOM_ICONS_DIR).apply { mkdirs() }
                val fileName = "${UUID.randomUUID()}.png"
                val file = File(customIconsDir, fileName)
                var success = false
                FileOutputStream(file).use { out ->
                    success = squareBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (orientedBitmap != bitmap) {
                    bitmap.recycle()
                }
                if (squareBitmap != orientedBitmap) {
                    orientedBitmap.recycle()
                }
                squareBitmap.recycle()
                if (!success) {
                    file.delete()
                    return null
                }
                fileName
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to save local icon from $uri", t)
                null
            }
        }

        private fun decodeSampledBitmap(
            context: Context,
            uri: Uri,
            reqWidth: Int,
            reqHeight: Int,
        ): Bitmap? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) return null

            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            return context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        }

        private fun calculateInSampleSize(
            options: BitmapFactory.Options,
            reqWidth: Int,
            reqHeight: Int,
        ): Int {
            val (height: Int, width: Int) = options.outHeight to options.outWidth
            var inSampleSize = 1
            if (height > reqHeight || width > reqWidth) {
                val halfHeight: Int = height / 2
                val halfWidth: Int = width / 2
                while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize
        }

        private fun applyExifOrientation(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
            val orientation = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_UNDEFINED,
                    )
                } ?: ExifInterface.ORIENTATION_UNDEFINED
            } catch (_: Throwable) {
                ExifInterface.ORIENTATION_UNDEFINED
            }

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
            return try {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } catch (_: Throwable) {
                bitmap
            }
        }

        private fun centerCropToSquare(bitmap: Bitmap): Bitmap {
            val width = bitmap.width
            val height = bitmap.height
            if (width == height) return bitmap
            val size = minOf(width, height)
            val x = (width - size) / 2
            val y = (height - size) / 2
            return try {
                Bitmap.createBitmap(bitmap, x, y, size, size)
            } catch (_: Throwable) {
                bitmap
            }
        }
    }
}
