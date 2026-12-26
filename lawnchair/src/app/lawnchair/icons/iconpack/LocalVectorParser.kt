package app.lawnchair.icons.iconpack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import androidx.core.graphics.PathParser
import com.caverock.androidsvg.SVG
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Represents a parsed vector graphic (SVG, SVGZ, EPS, Android VectorDrawable XML, or PDF)
 * that can be rendered cleanly into a bitmap or cropped canvas.
 */
interface LocalVectorGraphic {
    val width: Float
    val height: Float

    fun render(canvas: Canvas, dstWidth: Float, dstHeight: Float)

    fun renderPreviewBitmap(maxDimPx: Int = 1024): Bitmap {
        val safeW = max(1f, width)
        val safeH = max(1f, height)
        val scale = maxDimPx.toFloat() / max(safeW, safeH)
        val bmpW = max(1, (safeW * scale).roundToInt())
        val bmpH = max(1, (safeH * scale).roundToInt())
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        render(canvas, bmpW.toFloat(), bmpH.toFloat())
        return bitmap
    }

    fun renderCroppedSquare(
        outputSizePx: Int,
        matrix: Matrix,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(outputSizePx, outputSizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.save()
        canvas.concat(matrix)
        render(canvas, width, height)
        canvas.restore()
        return bitmap
    }

    fun close() {}
}

enum class VectorTextFormat {
    SVG,
    VECTOR_XML,
    EPS,
}

object LocalVectorParser {
    private const val TAG = "LocalVectorParser"
    private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_SVG_BYTES = 4 * 1024 * 1024
    private const val MAX_CLIPBOARD_CHARS = 4 * 1024 * 1024
    private const val DEFAULT_SIZE = 512f
    private const val MAX_EPS_TOKENS = 200_000
    private const val MAX_EPS_OPS = 150_000

    private val SVG_OPEN_REGEX = Regex("""<svg\b""", RegexOption.IGNORE_CASE)
    private val SVG_CLOSE_OR_SELF_REGEX = Regex("""</svg\s*>|<svg\b[^>]*/>""", RegexOption.IGNORE_CASE)
    private val VECTOR_OPEN_REGEX = Regex("""<vector\b""", RegexOption.IGNORE_CASE)
    private val VECTOR_HINT_REGEX = Regex("""</vector\s*>|pathData\s*=""", RegexOption.IGNORE_CASE)
    private val EPS_HINT_REGEX = Regex("""%%BoundingBox|%%HiResBoundingBox|\b(moveto|lineto|curveto)\b""")

    /**
     * Quickly detects whether plain clipboard text contains SVG, Android VectorDrawable XML,
     * or EPS/PostScript vector markup (returning null for ordinary non-vector text).
     */
    fun detectVectorTextFormat(rawText: CharSequence?): VectorTextFormat? {
        if (rawText.isNullOrBlank() || rawText.length > MAX_CLIPBOARD_CHARS) return null
        val text = decodeSvgDataUriIfNeeded(rawText.toString())?.let { String(it, Charsets.UTF_8) }
            ?: rawText.toString()
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        if (SVG_OPEN_REGEX.containsMatchIn(trimmed) && SVG_CLOSE_OR_SELF_REGEX.containsMatchIn(trimmed)) {
            return VectorTextFormat.SVG
        }
        if (VECTOR_OPEN_REGEX.containsMatchIn(trimmed) && VECTOR_HINT_REGEX.containsMatchIn(trimmed)) {
            return VectorTextFormat.VECTOR_XML
        }
        if (trimmed.startsWith("%!PS", ignoreCase = true) && EPS_HINT_REGEX.containsMatchIn(trimmed)) {
            return VectorTextFormat.EPS
        }
        return null
    }

    /**
     * Parses raw copied SVG, VectorDrawable XML, or EPS text into a [LocalVectorGraphic].
     */
    fun loadFromText(rawText: CharSequence?): LocalVectorGraphic? {
        if (rawText.isNullOrBlank() || rawText.length > MAX_CLIPBOARD_CHARS) return null
        return try {
            val textStr = rawText.toString()
            val dataUriBytes = decodeSvgDataUriIfNeeded(textStr)
            if (dataUriBytes != null) {
                return parseSvgStream(ByteArrayInputStream(ensureSvgNamespace(dataUriBytes)))
            }
            val format = detectVectorTextFormat(textStr) ?: return null
            val bytes = textStr.trim().toByteArray(Charsets.UTF_8)
            when (format) {
                VectorTextFormat.SVG -> parseSvgStream(ByteArrayInputStream(ensureSvgNamespace(bytes)))
                VectorTextFormat.VECTOR_XML -> parseVectorDrawableXml(bytes)
                VectorTextFormat.EPS -> parseEps(textStr.trim().toByteArray(Charsets.ISO_8859_1))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse vector from clipboard text", t)
            null
        }
    }

    private fun decodeSvgDataUriIfNeeded(raw: String): ByteArray? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("data:image/svg+xml", ignoreCase = true)) return null
        val commaIndex = trimmed.indexOf(',')
        if (commaIndex <= 0 || commaIndex >= trimmed.length - 1) return null
        val meta = trimmed.substring(0, commaIndex).lowercase(Locale.ROOT)
        val payload = trimmed.substring(commaIndex + 1)
        if (payload.length > MAX_CLIPBOARD_CHARS) return null
        return try {
            val decoded = if (meta.contains(";base64")) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
            }
            if (decoded.size > MAX_SVG_BYTES) null else decoded
        } catch (_: Throwable) {
            null
        }
    }

    private fun ensureSvgNamespace(bytes: ByteArray): ByteArray {
        val text = String(bytes, Charsets.UTF_8)
        if (text.contains("xmlns=", ignoreCase = true) || text.contains("xmlns:", ignoreCase = true)) {
            return bytes
        }
        val replaced = SVG_OPEN_REGEX.replaceFirst(text, """<svg xmlns="http://www.w3.org/2000/svg"""")
        return replaced.toByteArray(Charsets.UTF_8)
    }

    fun load(context: Context, uri: Uri): LocalVectorGraphic? {
        return try {
            val fileName = queryDisplayName(context, uri)?.lowercase(Locale.ROOT).orEmpty()
            val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT).orEmpty()
            val rawBytes = readBytesLimited(context, uri) ?: return null
            if (rawBytes.isEmpty()) return null

            val isGzip = rawBytes.size >= 2 &&
                rawBytes[0] == 0x1F.toByte() &&
                rawBytes[1] == 0x8B.toByte()

            if (isGzip || fileName.endsWith(".svgz")) {
                val inflated = GZIPInputStream(ByteArrayInputStream(rawBytes)).use {
                    readStreamLimited(it, maxBytes = MAX_SVG_BYTES)
                } ?: return null
                return parseSvgStream(ByteArrayInputStream(inflated))
            }

            if (isPdf(rawBytes) || fileName.endsWith(".pdf") || mimeType == "application/pdf") {
                parsePdf(context, rawBytes)?.let { return it }
            }

            val looksLikeEps = isDosEps(rawBytes) ||
                fileName.endsWith(".eps") ||
                fileName.endsWith(".ps") ||
                mimeType.contains("postscript") ||
                mimeType.contains("eps") ||
                startsWithAscii(rawBytes, "%!PS")

            if (looksLikeEps) {
                parseEps(rawBytes)?.let { return it }
            }

            val looksLikeSvg = fileName.endsWith(".svg") ||
                mimeType.contains("svg") ||
                containsAsciiHeader(rawBytes, "<svg")

            if (looksLikeSvg) {
                if (rawBytes.size > MAX_SVG_BYTES) return null
                parseSvgStream(ByteArrayInputStream(rawBytes))?.let { return it }
            }

            val looksLikeVectorXml = fileName.endsWith(".xml") ||
                containsAsciiHeader(rawBytes, "<vector")

            if (looksLikeVectorXml) {
                parseVectorDrawableXml(rawBytes)?.let { return it }
            }

            // Last-chance fallbacks when extension/MIME is missing
            (if (rawBytes.size <= MAX_SVG_BYTES) parseSvgStream(ByteArrayInputStream(rawBytes)) else null)
                ?: parseVectorDrawableXml(rawBytes)
                ?: parseEps(rawBytes)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse vector from $uri", t)
            null
        }
    }

    /**
     * Converts a rendered vector bitmap into a white-on-transparent alpha mask so it can be
     * tinted dynamically with the launcher's accent color.
     *
     * - Transparent vectors (most SVGs/icons/EPS) keep their exact alpha channel.
     * - Fully opaque vectors (e.g., black logo on a solid white background) convert luminance
     *   distance from the detected background brightness into alpha.
     */
    fun analyzeTransparencyAndBackground(source: Bitmap): Pair<Boolean, Float> {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        var transparentCount = 0
        for (px in pixels) {
            if ((px ushr 24) < 245) transparentCount++
        }
        val hasTransparency = transparentCount > (pixels.size / 20)
        val bgLuminance = if (hasTransparency) 0f else estimateBorderLuminance(pixels, w, h)
        return hasTransparency to bgLuminance
    }

    fun extractVectorMask(
        source: Bitmap,
        knownHasTransparency: Boolean? = null,
        knownBgLuminance: Float? = null,
    ): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        val hasTransparency = knownHasTransparency ?: run {
            var transparentCount = 0
            for (px in pixels) {
                if ((px ushr 24) < 245) transparentCount++
            }
            transparentCount > (pixels.size / 20)
        }
        val outPixels = IntArray(pixels.size)

        if (hasTransparency) {
            for (i in pixels.indices) {
                val alpha = pixels[i] ushr 24
                outPixels[i] = if (alpha > 0) (alpha shl 24) or 0x00FFFFFF else 0
            }
        } else {
            val bgLuminance = knownBgLuminance ?: estimateBorderLuminance(pixels, w, h)
            for (i in pixels.indices) {
                val px = pixels[i]
                val srcAlpha = (px ushr 24) / 255f
                if (srcAlpha <= 0f) {
                    outPixels[i] = 0
                    continue
                }
                val lum = luminanceOf(px)
                val diff = abs(lum - bgLuminance)
                // Map contrast relative to border background into alpha with a soft threshold,
                // preserving transparent margins created when cropping outside the vector bounds.
                val contrastAlpha = ((diff - 0.06f) / 0.55f).coerceIn(0f, 1f)
                val a = (contrastAlpha * srcAlpha * 255f).roundToInt()
                outPixels[i] = if (a > 0) (a shl 24) or 0x00FFFFFF else 0
            }
        }

        return Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Returns a new bitmap tinted with [accentColor] using SRC_IN blending.
     */
    fun applyAccentTint(maskBitmap: Bitmap, accentColor: Int): Bitmap {
        val out = Bitmap.createBitmap(maskBitmap.width, maskBitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
            colorFilter = PorterDuffColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
        }
        canvas.drawBitmap(maskBitmap, 0f, 0f, paint)
        return out
    }

    private fun estimateBorderLuminance(pixels: IntArray, w: Int, h: Int): Float {
        if (w <= 0 || h <= 0) return 1f
        var sum = 0f
        var count = 0
        val stepX = max(1, w / 16)
        val stepY = max(1, h / 16)
        var x = 0
        while (x < w) {
            sum += luminanceOf(pixels[x])
            sum += luminanceOf(pixels[(h - 1) * w + x])
            count += 2
            x += stepX
        }
        var y = 0
        while (y < h) {
            sum += luminanceOf(pixels[y * w])
            sum += luminanceOf(pixels[y * w + (w - 1)])
            count += 2
            y += stepY
        }
        return if (count > 0) sum / count else 1f
    }

    private fun luminanceOf(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }

    private fun readBytesLimited(context: Context, uri: Uri): ByteArray? {
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            readStreamLimited(stream)
        }
    }

    private fun readStreamLimited(stream: InputStream, maxBytes: Int = MAX_FILE_BYTES): ByteArray? {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                Log.w(TAG, "Vector file exceeds max allowed size of $maxBytes bytes")
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun isPdf(bytes: ByteArray): Boolean = startsWithAscii(bytes, "%PDF-")

    private fun isDosEps(bytes: ByteArray): Boolean {
        return bytes.size >= 30 &&
            bytes[0] == 0xC5.toByte() &&
            bytes[1] == 0xD0.toByte() &&
            bytes[2] == 0xD3.toByte() &&
            bytes[3] == 0xC6.toByte()
    }

    private fun startsWithAscii(bytes: ByteArray, prefix: String): Boolean {
        val limit = min(bytes.size, 64)
        val header = String(bytes, 0, limit, Charsets.ISO_8859_1).trimStart()
        return header.startsWith(prefix, ignoreCase = true)
    }

    private fun containsAsciiHeader(bytes: ByteArray, token: String): Boolean {
        val limit = min(bytes.size, 4096)
        val header = String(bytes, 0, limit, Charsets.UTF_8)
        return header.contains(token, ignoreCase = true)
    }

    private fun parseSvgStream(inputStream: InputStream): LocalVectorGraphic? {
        return try {
            val svg = inputStream.use { SVG.getFromInputStream(it) } ?: return null
            val viewBox = svg.documentViewBox
            var w = svg.documentWidth
            var h = svg.documentHeight
            if ((w <= 0f || h <= 0f) && viewBox != null && viewBox.width() > 0f && viewBox.height() > 0f) {
                w = viewBox.width()
                h = viewBox.height()
            }
            if (w <= 0f || h <= 0f) {
                w = DEFAULT_SIZE
                h = DEFAULT_SIZE
            }
            if (viewBox == null) {
                svg.setDocumentViewBox(0f, 0f, w, h)
            }
            svg.documentWidth = w
            svg.documentHeight = h
            SvgVectorGraphic(svg, w, h)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse SVG", t)
            null
        }
    }

    private fun parsePdf(context: Context, bytes: ByteArray): LocalVectorGraphic? {
        val tempFile = File.createTempFile("local_vec_", ".pdf", context.cacheDir)
        return try {
            FileOutputStream(tempFile).use { it.write(bytes) }
            val pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd.use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val pageW = max(1, page.width).toFloat()
                        val pageH = max(1, page.height).toFloat()
                        val maxDim = 1536f
                        val scale = maxDim / max(pageW, pageH)
                        val bmpW = max(1, (pageW * scale).roundToInt())
                        val bmpH = max(1, (pageH * scale).roundToInt())
                        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        BitmapVectorGraphic(bmp)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse PDF", t)
            null
        } finally {
            tempFile.delete()
        }
    }

    private fun parseVectorDrawableXml(bytes: ByteArray): LocalVectorGraphic? {
        return try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
            }
            val parser = factory.newPullParser()
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

            var viewportW = 24f
            var viewportH = 24f
            var foundVector = false
            val drawOps = mutableListOf<VectorDrawOp>()
            val matrixStack = ArrayDeque<Matrix>()
            matrixStack.addLast(Matrix())

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "vector" -> {
                                foundVector = true
                                viewportW = getXmlFloat(parser, "viewportWidth")
                                    ?: getXmlFloat(parser, "width")
                                    ?: 24f
                                viewportH = getXmlFloat(parser, "viewportHeight")
                                    ?: getXmlFloat(parser, "height")
                                    ?: 24f
                            }

                            "group" -> {
                                val parent = Matrix(matrixStack.last())
                                val pivotX = getXmlFloat(parser, "pivotX") ?: 0f
                                val pivotY = getXmlFloat(parser, "pivotY") ?: 0f
                                val scaleX = getXmlFloat(parser, "scaleX") ?: 1f
                                val scaleY = getXmlFloat(parser, "scaleY") ?: 1f
                                val rotation = getXmlFloat(parser, "rotation") ?: 0f
                                val translateX = getXmlFloat(parser, "translateX") ?: 0f
                                val translateY = getXmlFloat(parser, "translateY") ?: 0f
                                val local = Matrix().apply {
                                    postTranslate(-pivotX, -pivotY)
                                    postScale(scaleX, scaleY)
                                    postRotate(rotation)
                                    postTranslate(pivotX + translateX, pivotY + translateY)
                                }
                                parent.preConcat(local)
                                matrixStack.addLast(parent)
                            }

                            "path" -> {
                                val pathData = getXmlString(parser, "pathData")
                                if (!pathData.isNullOrBlank()) {
                                    val basePath = PathParser.createPathFromPathData(pathData)
                                    if (basePath != null) {
                                        val fillType = getXmlString(parser, "fillType")
                                        if (fillType == "evenOdd" || fillType == "1") {
                                            basePath.fillType = Path.FillType.EVEN_ODD
                                        }
                                        val transformed = Path()
                                        basePath.transform(matrixStack.last(), transformed)

                                        val fillColorStr = getXmlString(parser, "fillColor")
                                        val fillAlpha = (getXmlFloat(parser, "fillAlpha") ?: 1f).coerceIn(0f, 1f)
                                        val fillColor = parseXmlColor(fillColorStr, fillAlpha)

                                        val strokeColorStr = getXmlString(parser, "strokeColor")
                                        val strokeAlpha = (getXmlFloat(parser, "strokeAlpha") ?: 1f).coerceIn(0f, 1f)
                                        val strokeWidth = getXmlFloat(parser, "strokeWidth") ?: 0f
                                        val strokeColor = parseXmlColor(strokeColorStr, strokeAlpha)

                                        val cap = when (getXmlString(parser, "strokeLineCap")) {
                                            "round", "1" -> Paint.Cap.ROUND
                                            "square", "2" -> Paint.Cap.SQUARE
                                            else -> Paint.Cap.BUTT
                                        }
                                        val join = when (getXmlString(parser, "strokeLineJoin")) {
                                            "round", "1" -> Paint.Join.ROUND
                                            "bevel", "2" -> Paint.Join.BEVEL
                                            else -> Paint.Join.MITER
                                        }
                                        val miter = getXmlFloat(parser, "strokeMiterLimit") ?: 4f

                                        if (fillColor != null) {
                                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                                style = Paint.Style.FILL
                                                color = fillColor
                                            }
                                            drawOps.add(VectorDrawOp(transformed, paint))
                                        }
                                        if (strokeColor != null && strokeWidth > 0f) {
                                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                                style = Paint.Style.STROKE
                                                color = strokeColor
                                                this.strokeWidth = strokeWidth
                                                strokeCap = cap
                                                strokeJoin = join
                                                strokeMiter = miter
                                            }
                                            drawOps.add(VectorDrawOp(transformed, paint))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        if (parser.name == "group" && matrixStack.size > 1) {
                            matrixStack.removeLast()
                        }
                    }
                }
                eventType = parser.next()
            }

            if (!foundVector || drawOps.isEmpty()) return null
            PathsVectorGraphic(
                drawOps = drawOps,
                width = max(1f, viewportW),
                height = max(1f, viewportH),
                boundsLeft = 0f,
                boundsTop = 0f,
                flipY = false,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse VectorDrawable XML", t)
            null
        }
    }

    private fun getXmlString(parser: XmlPullParser, name: String): String? {
        return parser.getAttributeValue("http://schemas.android.com/apk/res/android", name)
            ?: parser.getAttributeValue(null, name)
    }

    private fun getXmlFloat(parser: XmlPullParser, name: String): Float? {
        val raw = getXmlString(parser, name)?.trim() ?: return null
        val cleaned = raw
            .removeSuffix("dp")
            .removeSuffix("dip")
            .removeSuffix("sp")
            .removeSuffix("px")
        return cleaned.toFloatOrNull()
    }

    private fun parseXmlColor(raw: String?, alphaMultiplier: Float): Int? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        val parsed = try {
            if (trimmed.startsWith("#")) Color.parseColor(trimmed) else null
        } catch (_: Throwable) {
            null
        } ?: return null
        val baseAlpha = Color.alpha(parsed)
        val combinedAlpha = (baseAlpha * alphaMultiplier).roundToInt().coerceIn(0, 255)
        if (combinedAlpha == 0) return null
        return Color.argb(combinedAlpha, Color.red(parsed), Color.green(parsed), Color.blue(parsed))
    }

    /**
     * Parses a practical vector subset of Encapsulated PostScript (.eps / .ps), including
     * DOS EPS binary headers, BoundingBox comments, procedure aliases, transforms, paths,
     * cubic Beziers, arcs, fill/eofill/stroke operators, and RGB/CMYK/gray colors.
     */
    private fun parseEps(rawBytes: ByteArray): LocalVectorGraphic? {
        return try {
            val psBytes = extractPostScriptSection(rawBytes)
            val text = String(psBytes, Charsets.ISO_8859_1)
            val boundingBox = parseEpsBoundingBox(text)
            val tokens = tokenizePostScript(text)
            if (tokens.isEmpty()) return null

            val interpreter = EpsInterpreter(tokens)
            val ops = interpreter.run()
            if (ops.isEmpty()) return null

            val computedBounds = RectF()
            var hasBounds = false
            val tmp = RectF()
            for (op in ops) {
                op.path.computeBounds(tmp, true)
                if (!tmp.isEmpty || tmp.left != 0f || tmp.top != 0f) {
                    if (!hasBounds) {
                        computedBounds.set(tmp)
                        hasBounds = true
                    } else {
                        computedBounds.union(tmp)
                    }
                }
            }

            val finalBounds = boundingBox?.takeIf { it.width() > 0f && it.height() > 0f }
                ?: if (hasBounds && computedBounds.width() > 0f && computedBounds.height() > 0f) {
                    computedBounds
                } else {
                    return null
                }

            PathsVectorGraphic(
                drawOps = ops,
                width = finalBounds.width(),
                height = finalBounds.height(),
                boundsLeft = finalBounds.left,
                boundsTop = finalBounds.top,
                flipY = true,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse EPS", t)
            null
        }
    }

    private fun extractPostScriptSection(bytes: ByteArray): ByteArray {
        if (!isDosEps(bytes)) return bytes
        val offset = readLittleEndianInt(bytes, 4)
        val length = readLittleEndianInt(bytes, 8)
        if (offset < 0 || length <= 0 || offset.toLong() + length.toLong() > bytes.size.toLong()) {
            return bytes
        }
        return bytes.copyOfRange(offset, offset + length)
    }

    private fun readLittleEndianInt(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun parseEpsBoundingBox(text: String): RectF? {
        val hiRes = Regex("""%%HiResBoundingBox:\s*([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)""")
        val std = Regex("""%%BoundingBox:\s*([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)\s+([-\d.]+)""")
        val match = hiRes.find(text) ?: std.find(text) ?: return null
        val llx = match.groupValues[1].toFloatOrNull() ?: return null
        val lly = match.groupValues[2].toFloatOrNull() ?: return null
        val urx = match.groupValues[3].toFloatOrNull() ?: return null
        val ury = match.groupValues[4].toFloatOrNull() ?: return null
        if (urx <= llx || ury <= lly) return null
        return RectF(llx, lly, urx, ury)
    }

    private sealed class PsToken {
        data class Num(val value: Float) : PsToken()
        data class Word(val value: String) : PsToken()
        data class LiteralName(val value: String) : PsToken()
        data class Str(val value: String) : PsToken()
        data class Arr(val items: List<PsToken>) : PsToken()
        data class Proc(val items: List<PsToken>) : PsToken()
    }

    private fun tokenizePostScript(input: String): List<PsToken> {
        val root = mutableListOf<PsToken>()
        val containerStack = ArrayDeque<Pair<Char, MutableList<PsToken>>>()
        var i = 0
        val n = input.length
        var tokenCount = 0

        fun emit(token: PsToken) {
            if (tokenCount++ > MAX_EPS_TOKENS) return
            val target = containerStack.lastOrNull()?.second ?: root
            target.add(token)
        }

        while (i < n && tokenCount <= MAX_EPS_TOKENS) {
            val ch = input[i]
            when {
                ch.isWhitespace() -> i++

                ch == '%' -> {
                    while (i < n && input[i] != '\n' && input[i] != '\r') i++
                }

                ch == '{' -> {
                    containerStack.addLast('{' to mutableListOf())
                    i++
                }

                ch == '}' -> {
                    if (containerStack.lastOrNull()?.first == '{') {
                        val items = containerStack.removeLast().second
                        emit(PsToken.Proc(items))
                    }
                    i++
                }

                ch == '[' -> {
                    containerStack.addLast('[' to mutableListOf())
                    i++
                }

                ch == ']' -> {
                    if (containerStack.lastOrNull()?.first == '[') {
                        val items = containerStack.removeLast().second
                        emit(PsToken.Arr(items))
                    }
                    i++
                }

                ch == '(' -> {
                    i++
                    var depth = 1
                    val sb = StringBuilder()
                    while (i < n && depth > 0) {
                        val c = input[i]
                        if (c == '\\' && i + 1 < n) {
                            sb.append(input[i + 1])
                            i += 2
                        } else if (c == '(') {
                            depth++
                            sb.append(c)
                            i++
                        } else if (c == ')') {
                            depth--
                            if (depth > 0) sb.append(c)
                            i++
                        } else {
                            sb.append(c)
                            i++
                        }
                    }
                    emit(PsToken.Str(sb.toString()))
                }

                ch == '/' -> {
                    i++
                    val start = i
                    while (i < n && !isPsDelimiter(input[i])) i++
                    emit(PsToken.LiteralName(input.substring(start, i)))
                }

                ch == '<' -> {
                    if (i + 1 < n && input[i + 1] == '<') {
                        emit(PsToken.Word("<<"))
                        i += 2
                    } else {
                        i++
                        while (i < n && input[i] != '>') i++
                        if (i < n) i++
                        emit(PsToken.Str(""))
                    }
                }

                ch == '>' -> {
                    if (i + 1 < n && input[i + 1] == '>') {
                        emit(PsToken.Word(">>"))
                        i += 2
                    } else {
                        i++
                    }
                }

                else -> {
                    val start = i
                    while (i < n && !isPsDelimiter(input[i])) i++
                    val word = input.substring(start, i)
                    val num = word.toFloatOrNull()
                    if (num != null && num.isFinite()) {
                        emit(PsToken.Num(num))
                    } else {
                        emit(PsToken.Word(word))
                    }
                }
            }
        }
        return root
    }

    private fun isPsDelimiter(c: Char): Boolean {
        return c.isWhitespace() || c == '(' || c == ')' || c == '<' || c == '>' ||
            c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%'
    }

    private data class EpsState(
        var matrix: Matrix = Matrix(),
        var fillColor: Int = Color.BLACK,
        var strokeColor: Int = Color.BLACK,
        var lineWidth: Float = 1f,
        var lineCap: Paint.Cap = Paint.Cap.BUTT,
        var lineJoin: Paint.Join = Paint.Join.MITER,
        var miterLimit: Float = 4f,
    ) {
        fun copyState(): EpsState = copy(matrix = Matrix(matrix))
    }

    private class EpsInterpreter(private val rootTokens: List<PsToken>) {
        private val stack = ArrayDeque<PsToken>()
        private val stateStack = ArrayDeque<EpsState>()
        private val dict = mutableMapOf<String, PsToken>()
        private var state = EpsState()
        private var currentPath = Path()
        private var hasCurrentPoint = false
        private var currentX = 0f
        private var currentY = 0f
        private val ops = mutableListOf<VectorDrawOp>()
        private var opCount = 0

        fun run(): List<VectorDrawOp> {
            execList(rootTokens, depth = 0)
            return ops
        }

        private fun execList(tokens: List<PsToken>, depth: Int) {
            if (depth > 8) return
            for (token in tokens) {
                if (opCount++ > MAX_EPS_OPS) return
                when (token) {
                    is PsToken.Word -> execWord(token.value, depth)
                    else -> stack.addLast(token)
                }
            }
        }

        private fun popNum(): Float? {
            if (stack.isEmpty()) return null
            val t = stack.removeLast()
            return (t as? PsToken.Num)?.value
        }

        private fun popMatrix(arr: PsToken.Arr): Matrix? {
            if (arr.items.size != 6) return null
            val vals = arr.items.map { (it as? PsToken.Num)?.value ?: return null }
            return Matrix().apply {
                setValues(
                    floatArrayOf(
                        vals[0], vals[2], vals[4],
                        vals[1], vals[3], vals[5],
                        0f, 0f, 1f,
                    ),
                )
            }
        }

        private fun pushPoint(x: Float, y: Float, move: Boolean) {
            val pts = floatArrayOf(x, y)
            state.matrix.mapPoints(pts)
            if (move) {
                currentPath.moveTo(pts[0], pts[1])
            } else {
                currentPath.lineTo(pts[0], pts[1])
            }
            currentX = x
            currentY = y
            hasCurrentPoint = true
        }

        private fun pushCubic(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            val pts = floatArrayOf(x1, y1, x2, y2, x3, y3)
            state.matrix.mapPoints(pts)
            currentPath.cubicTo(pts[0], pts[1], pts[2], pts[3], pts[4], pts[5])
            currentX = x3
            currentY = y3
            hasCurrentPoint = true
        }

        private fun emitFill(evenOdd: Boolean) {
            val p = Path(currentPath)
            if (evenOdd) p.fillType = Path.FillType.EVEN_ODD
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = state.fillColor
            }
            ops.add(VectorDrawOp(p, paint))
        }

        private fun emitStroke() {
            val p = Path(currentPath)
            val matrixScale = floatArrayOf(1f, 0f, 0f, 1f)
            state.matrix.mapVectors(matrixScale)
            val scaleFactor = max(
                abs(hypot(matrixScale[0], matrixScale[1])),
                abs(hypot(matrixScale[2], matrixScale[3])),
            ).coerceAtLeast(0.01f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = state.strokeColor
                strokeWidth = state.lineWidth * scaleFactor
                strokeCap = state.lineCap
                strokeJoin = state.lineJoin
                strokeMiter = state.miterLimit
            }
            ops.add(VectorDrawOp(p, paint))
        }

        private fun hypot(x: Float, y: Float): Float = kotlin.math.hypot(x.toDouble(), y.toDouble()).toFloat()

        private fun clearPath() {
            currentPath = Path()
            hasCurrentPoint = false
        }

        private fun cmykToColor(c: Float, m: Float, y: Float, k: Float): Int {
            val r = ((1f - c) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
            val g = ((1f - m) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
            val b = ((1f - y) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
            return Color.rgb(r, g, b)
        }

        private fun rgbToColor(r: Float, g: Float, b: Float): Int {
            return Color.rgb(
                (r * 255f).roundToInt().coerceIn(0, 255),
                (g * 255f).roundToInt().coerceIn(0, 255),
                (b * 255f).roundToInt().coerceIn(0, 255),
            )
        }

        private fun execWord(word: String, depth: Int) {
            val defined = dict[word]
            if (defined != null && word != "def") {
                when (defined) {
                    is PsToken.Proc -> execList(defined.items, depth + 1)
                    else -> stack.addLast(defined)
                }
                return
            }

            when (word) {
                "def", "bdef", "ldef", "nd" -> {
                    if (stack.size >= 2) {
                        val value = stack.removeLast()
                        val key = stack.removeLast()
                        if (key is PsToken.LiteralName) {
                            dict[key.value] = value
                        }
                    }
                }

                "bind", "readonly", "noaccess", "executeonly", "cvx" -> Unit

                "pop" -> if (stack.isNotEmpty()) stack.removeLast()

                "dup" -> stack.lastOrNull()?.let { stack.addLast(it) }

                "exch" -> {
                    if (stack.size >= 2) {
                        val a = stack.removeLast()
                        val b = stack.removeLast()
                        stack.addLast(a)
                        stack.addLast(b)
                    }
                }

                "gsave", "q" -> stateStack.addLast(state.copyState())

                "grestore", "Q" -> if (stateStack.isNotEmpty()) state = stateStack.removeLast()

                "translate" -> {
                    val ty = popNum() ?: return
                    val tx = popNum() ?: return
                    state.matrix.preTranslate(tx, ty)
                }

                "scale" -> {
                    val sy = popNum() ?: return
                    val sx = popNum() ?: return
                    state.matrix.preScale(sx, sy)
                }

                "rotate" -> {
                    val deg = popNum() ?: return
                    state.matrix.preRotate(deg)
                }

                "concat", "cm" -> {
                    val arr = stack.removeLastOrNull() as? PsToken.Arr ?: return
                    val m = popMatrix(arr) ?: return
                    state.matrix.preConcat(m)
                }

                "setlinewidth", "w" -> {
                    val lw = popNum() ?: return
                    state.lineWidth = lw.coerceAtLeast(0f)
                }

                "setlinecap", "J" -> {
                    val cap = popNum()?.roundToInt() ?: return
                    state.lineCap = when (cap) {
                        1 -> Paint.Cap.ROUND
                        2 -> Paint.Cap.SQUARE
                        else -> Paint.Cap.BUTT
                    }
                }

                "setlinejoin", "j" -> {
                    val join = popNum()?.roundToInt() ?: return
                    state.lineJoin = when (join) {
                        1 -> Paint.Join.ROUND
                        2 -> Paint.Join.BEVEL
                        else -> Paint.Join.MITER
                    }
                }

                "setmiterlimit", "M" -> {
                    val miter = popNum() ?: return
                    state.miterLimit = miter.coerceAtLeast(1f)
                }

                "setgray" -> {
                    val g = popNum() ?: return
                    val c = rgbToColor(g, g, g)
                    state.fillColor = c
                    state.strokeColor = c
                }

                "g" -> {
                    val g = popNum() ?: return
                    state.fillColor = rgbToColor(g, g, g)
                }

                "G" -> {
                    val g = popNum() ?: return
                    state.strokeColor = rgbToColor(g, g, g)
                }

                "setrgbcolor" -> {
                    val b = popNum() ?: return
                    val g = popNum() ?: return
                    val r = popNum() ?: return
                    val c = rgbToColor(r, g, b)
                    state.fillColor = c
                    state.strokeColor = c
                }

                "rg" -> {
                    val b = popNum() ?: return
                    val g = popNum() ?: return
                    val r = popNum() ?: return
                    state.fillColor = rgbToColor(r, g, b)
                }

                "RG" -> {
                    val b = popNum() ?: return
                    val g = popNum() ?: return
                    val r = popNum() ?: return
                    state.strokeColor = rgbToColor(r, g, b)
                }

                "setcmykcolor" -> {
                    val k = popNum() ?: return
                    val y = popNum() ?: return
                    val m = popNum() ?: return
                    val c = popNum() ?: return
                    val col = cmykToColor(c, m, y, k)
                    state.fillColor = col
                    state.strokeColor = col
                }

                "k" -> {
                    val k = popNum() ?: return
                    val y = popNum() ?: return
                    val m = popNum() ?: return
                    val c = popNum() ?: return
                    state.fillColor = cmykToColor(c, m, y, k)
                }

                "K" -> {
                    val k = popNum() ?: return
                    val y = popNum() ?: return
                    val m = popNum() ?: return
                    val c = popNum() ?: return
                    state.strokeColor = cmykToColor(c, m, y, k)
                }

                "newpath", "n" -> clearPath()

                "moveto", "m" -> {
                    val y = popNum() ?: return
                    val x = popNum() ?: return
                    pushPoint(x, y, move = true)
                }

                "rmoveto" -> {
                    val dy = popNum() ?: return
                    val dx = popNum() ?: return
                    if (hasCurrentPoint) {
                        pushPoint(currentX + dx, currentY + dy, move = true)
                    } else {
                        pushPoint(dx, dy, move = true)
                    }
                }

                "lineto", "l", "L" -> {
                    val y = popNum() ?: return
                    val x = popNum() ?: return
                    pushPoint(x, y, move = !hasCurrentPoint)
                }

                "rlineto" -> {
                    val dy = popNum() ?: return
                    val dx = popNum() ?: return
                    if (hasCurrentPoint) {
                        pushPoint(currentX + dx, currentY + dy, move = false)
                    }
                }

                "curveto", "c", "C" -> {
                    val y3 = popNum() ?: return
                    val x3 = popNum() ?: return
                    val y2 = popNum() ?: return
                    val x2 = popNum() ?: return
                    val y1 = popNum() ?: return
                    val x1 = popNum() ?: return
                    pushCubic(x1, y1, x2, y2, x3, y3)
                }

                "rcurveto" -> {
                    val dy3 = popNum() ?: return
                    val dx3 = popNum() ?: return
                    val dy2 = popNum() ?: return
                    val dx2 = popNum() ?: return
                    val dy1 = popNum() ?: return
                    val dx1 = popNum() ?: return
                    if (hasCurrentPoint) {
                        val bx = currentX
                        val by = currentY
                        pushCubic(bx + dx1, by + dy1, bx + dx2, by + dy2, bx + dx3, by + dy3)
                    }
                }

                "v", "V" -> {
                    val y3 = popNum() ?: return
                    val x3 = popNum() ?: return
                    val y2 = popNum() ?: return
                    val x2 = popNum() ?: return
                    pushCubic(currentX, currentY, x2, y2, x3, y3)
                }

                "y", "Y" -> {
                    val y3 = popNum() ?: return
                    val x3 = popNum() ?: return
                    val y1 = popNum() ?: return
                    val x1 = popNum() ?: return
                    pushCubic(x1, y1, x3, y3, x3, y3)
                }

                "arc", "arcn" -> {
                    val ang2 = popNum() ?: return
                    val ang1 = popNum() ?: return
                    val r = popNum() ?: return
                    val cy = popNum() ?: return
                    val cx = popNum() ?: return
                    val rawSweep = ang2 - ang1
                    if (!ang1.isFinite() || !ang2.isFinite() || !rawSweep.isFinite()) return
                    val sweep = if (word == "arc") {
                        when {
                            rawSweep >= 360f -> 360f

                            rawSweep >= 0f -> rawSweep

                            else -> {
                                val mod = rawSweep % 360f
                                if (mod < 0f) mod + 360f else mod
                            }
                        }
                    } else {
                        when {
                            rawSweep <= -360f -> -360f

                            rawSweep <= 0f -> rawSweep

                            else -> {
                                val mod = rawSweep % 360f
                                if (mod > 0f) mod - 360f else mod
                            }
                        }
                    }
                    val arcPath = Path().apply {
                        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
                        if (!hasCurrentPoint) {
                            arcTo(oval, ang1, sweep, true)
                        } else {
                            arcTo(oval, ang1, sweep, false)
                        }
                    }
                    arcPath.transform(state.matrix)
                    currentPath.addPath(arcPath)
                    val endRad = Math.toRadians(ang2.toDouble())
                    currentX = cx + (r * kotlin.math.cos(endRad)).toFloat()
                    currentY = cy + (r * kotlin.math.sin(endRad)).toFloat()
                    hasCurrentPoint = true
                }

                "closepath", "h" -> currentPath.close()

                "rectfill" -> {
                    val h = popNum() ?: return
                    val w = popNum() ?: return
                    val y = popNum() ?: return
                    val x = popNum() ?: return
                    clearPath()
                    pushPoint(x, y, move = true)
                    pushPoint(x + w, y, move = false)
                    pushPoint(x + w, y + h, move = false)
                    pushPoint(x, y + h, move = false)
                    currentPath.close()
                    emitFill(evenOdd = false)
                    clearPath()
                }

                "rectstroke" -> {
                    val h = popNum() ?: return
                    val w = popNum() ?: return
                    val y = popNum() ?: return
                    val x = popNum() ?: return
                    clearPath()
                    pushPoint(x, y, move = true)
                    pushPoint(x + w, y, move = false)
                    pushPoint(x + w, y + h, move = false)
                    pushPoint(x, y + h, move = false)
                    currentPath.close()
                    emitStroke()
                    clearPath()
                }

                "fill", "F" -> {
                    emitFill(evenOdd = false)
                    clearPath()
                }

                "f" -> {
                    currentPath.close()
                    emitFill(evenOdd = false)
                    clearPath()
                }

                "eofill", "f*" -> {
                    emitFill(evenOdd = true)
                    clearPath()
                }

                "stroke", "S" -> {
                    emitStroke()
                    clearPath()
                }

                "s" -> {
                    currentPath.close()
                    emitStroke()
                    clearPath()
                }

                "B" -> {
                    emitFill(evenOdd = false)
                    emitStroke()
                    clearPath()
                }

                "b" -> {
                    currentPath.close()
                    emitFill(evenOdd = false)
                    emitStroke()
                    clearPath()
                }

                "B*" -> {
                    emitFill(evenOdd = true)
                    emitStroke()
                    clearPath()
                }

                "b*" -> {
                    currentPath.close()
                    emitFill(evenOdd = true)
                    emitStroke()
                    clearPath()
                }

                "clip", "eoclip", "W", "W*", "showpage" -> Unit

                "atan" -> {
                    val den = popNum() ?: return
                    val num = popNum() ?: return
                    var deg = Math.toDegrees(atan2(num.toDouble(), den.toDouble())).toFloat()
                    if (deg < 0f) deg += 360f
                    stack.addLast(PsToken.Num(deg))
                }
            }
        }
    }

    private class SvgVectorGraphic(
        private val svg: SVG,
        override val width: Float,
        override val height: Float,
    ) : LocalVectorGraphic {
        override fun render(canvas: Canvas, dstWidth: Float, dstHeight: Float) {
            val rect = RectF(0f, 0f, dstWidth, dstHeight)
            svg.renderToCanvas(canvas, rect)
        }
    }

    private class BitmapVectorGraphic(
        private val bitmap: Bitmap,
    ) : LocalVectorGraphic {
        override val width: Float = bitmap.width.toFloat()
        override val height: Float = bitmap.height.toFloat()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        @Synchronized
        override fun render(canvas: Canvas, dstWidth: Float, dstHeight: Float) {
            if (bitmap.isRecycled) return
            val dst = RectF(0f, 0f, dstWidth, dstHeight)
            canvas.drawBitmap(bitmap, null, dst, paint)
        }

        @Synchronized
        override fun close() {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private data class VectorDrawOp(
        val path: Path,
        val paint: Paint,
    )

    private class PathsVectorGraphic(
        private val drawOps: List<VectorDrawOp>,
        override val width: Float,
        override val height: Float,
        private val boundsLeft: Float,
        private val boundsTop: Float,
        private val flipY: Boolean,
    ) : LocalVectorGraphic {
        override fun render(canvas: Canvas, dstWidth: Float, dstHeight: Float) {
            canvas.save()
            val scaleX = dstWidth / max(1e-3f, width)
            val scaleY = dstHeight / max(1e-3f, height)
            canvas.scale(scaleX, scaleY)
            if (flipY) {
                canvas.translate(0f, height)
                canvas.scale(1f, -1f)
                canvas.translate(-boundsLeft, -boundsTop)
            } else {
                canvas.translate(-boundsLeft, -boundsTop)
            }
            for (op in drawOps) {
                canvas.drawPath(op.path, op.paint)
            }
            canvas.restore()
        }
    }
}
