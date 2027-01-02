package app.lawnchair.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable

/** Lawnchair 2.0 style handling for old-style icons and white backgrounds. */
object LegacyIconWrapper {
    private const val SIZE = 432
    private const val VISIBLE = 288

    fun wrap(context: Context, icon: Drawable, colored: Boolean, replaceWhite: Boolean): Drawable {
        if (icon is AdaptiveIconDrawable) {
            // Subclasses such as the live clock are left alone.
            if (!replaceWhite || icon.javaClass != AdaptiveIconDrawable::class.java) return icon
            val back = icon.background ?: return icon
            val front = icon.foreground ?: return icon
            if (!render(back, 16).all { isWhite(it) }) return icon
            val color = mainColor(render(front, 96)) ?: return icon
            return AdaptiveIconDrawable(ColorDrawable(lighten(color)), front)
        }

        val full = Bitmap.createBitmap(VISIBLE, VISIBLE, Bitmap.Config.ARGB_8888)
        draw(icon, full)
        var source = trim(full)
        val isCircle = isCircle(source)
        val width = source.width
        val height = source.height

        // A tile, square or rounded, is opaque near all four corners.
        val x = width * 12 / 100
        val y = height * 12 / 100
        val tile = listOf(x to y, width - 1 - x to y, x to height - 1 - y, width - 1 - x to height - 1 - y)
            .all { (px, py) -> Color.alpha(source.getPixel(px, py)) > 200 }

        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val main = mainColor(pixels)
        var background = main?.takeIf { colored } ?: Color.WHITE
        var fill = tile || isCircle
        if (tile && main != null) background = main
        // A circle continues into its own rim colour.
        if (isCircle) {
            val rim = source.getPixel(width * 4 / 100, height / 2)
            if (!isWhite(rim)) background = rim or Color.BLACK
        }

        val whiteTile = tile && isWhite(source.getPixel(x, height / 2))
        if (replaceWhite && main != null && (whiteTile || isWhite(background))) {
            background = lighten(main)
            if (whiteTile) {
                source = clearWhite(source)
                fill = false
                full.eraseColor(Color.TRANSPARENT)
                Canvas(full).drawBitmap(source, null, Rect(0, 0, VISIBLE, VISIBLE), null)
            }
        } else if (whiteTile) {
            background = Color.WHITE
        }

        // Lawnchair 2.0: tiles and circles fill the visible area. Anything else keeps its
        // own padding and is scaled by the normalizer, then by 0.7 of the visible area.
        val drawn = if (fill) source else full
        val scaled = if (fill) {
            VISIBLE * 1.008f / minOf(drawn.width, drawn.height)
        } else {
            0.7f * normalizerScale(full)
        }
        val w = drawn.width * scaled
        val h = drawn.height * scaled
        val foreground = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val target = RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2)
        Canvas(foreground).drawBitmap(drawn, null, target, null)

        return AdaptiveIconDrawable(
            ColorDrawable(background),
            BitmapDrawable(context.resources, foreground),
        )
    }

    private fun isCircle(bitmap: Bitmap): Boolean {
        fun opaque(x: Float, y: Float) = Color.alpha(
            bitmap.getPixel((x * (bitmap.width - 1)).toInt(), (y * (bitmap.height - 1)).toInt()),
        ) > 200
        val round = bitmap.width * 100 / bitmap.height in 95..105
        val inside = listOf(
            .04f to .5f,
            .96f to .5f,
            .5f to .04f,
            .5f to .96f,
            .17f to .17f,
            .83f to .17f,
            .17f to .83f,
            .83f to .83f,
        )
        val outside = listOf(.12f to .12f, .88f to .12f, .12f to .88f, .88f to .88f)
        return round && inside.all { opaque(it.first, it.second) } && outside.none { opaque(it.first, it.second) }
    }

    /** Launcher3's IconNormalizer: compares the area of the icon's convex outline to its canvas. */
    private fun normalizerScale(bitmap: Bitmap): Float {
        val left = mutableListOf<Pair<Float, Float>>()
        val right = mutableListOf<Pair<Float, Float>>()
        for (y in 0 until bitmap.height) {
            var first = -1
            var last = -1
            for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 40) {
                    if (first < 0) first = x
                    last = x + 1
                }
            }
            if (first >= 0) {
                left.add(y.toFloat() to first.toFloat())
                right.add(y.toFloat() to -last.toFloat())
            }
        }
        if (left.size < 2) return 1f
        val starts = hull(left)
        val ends = hull(right)
        var area = 0f
        for (i in starts.indices) area += -ends[i] - starts[i]

        val boxWidth = -right.minOf { it.second } - left.minOf { it.second }
        val boxHeight = left.last().first - left.first().first + 1
        val fill = area / (boxWidth * boxHeight)
        val circle = 380f / 576
        val square = 375f / 576
        val quarterPi = (Math.PI / 4).toFloat()
        val required = if (fill < quarterPi) {
            circle
        } else {
            square + (circle - square) / (1 - quarterPi) * (1 - fill)
        }
        val total = area / (bitmap.width * bitmap.height)
        return if (total > required) kotlin.math.sqrt(required / total) else 1f
    }

    /** Lower convex outline of (row, edge) points, returned as one value per point. */
    private fun hull(points: List<Pair<Float, Float>>): FloatArray {
        val keep = mutableListOf<Int>()
        for (i in points.indices) {
            while (keep.size > 1) {
                val a = points[keep[keep.size - 2]]
                val b = points[keep.last()]
                val c = points[i]
                val cross = (b.first - a.first) * (c.second - a.second) -
                    (b.second - a.second) * (c.first - a.first)
                if (cross > 0) break
                keep.removeAt(keep.lastIndex)
            }
            keep.add(i)
        }
        val result = FloatArray(points.size)
        for (k in 1 until keep.size) {
            val a = points[keep[k - 1]]
            val b = points[keep[k]]
            for (i in keep[k - 1]..keep[k]) {
                val t = (points[i].first - a.first) / (b.first - a.first)
                result[i] = a.second + (b.second - a.second) * t
            }
        }
        return result
    }

    private fun draw(drawable: Drawable, bitmap: Bitmap) {
        val old = drawable.copyBounds()
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(Canvas(bitmap))
        drawable.bounds = old
    }

    private fun render(drawable: Drawable, size: Int): IntArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        draw(drawable, bitmap)
        return IntArray(size * size).also { bitmap.getPixels(it, 0, size, 0, 0, size, size) }
    }

    private fun isWhite(color: Int) = Color.alpha(color) > 240 &&
        Color.red(color) > 238 &&
        Color.green(color) > 238 &&
        Color.blue(color) > 238

    /** Most common colour that is not white, grouping near-identical shades. */
    private fun mainColor(pixels: IntArray): Int? = pixels
        .filter { Color.alpha(it) > 240 && !isWhite(it) }
        .groupBy { it and 0x00F0F0F0 }
        .values
        .maxByOrNull { it.size }
        ?.first()

    private fun lighten(color: Int): Int {
        fun mix(channel: Int) = channel + (255 - channel) * 3 / 4
        return Color.rgb(mix(Color.red(color)), mix(Color.green(color)), mix(Color.blue(color)))
    }

    private fun trim(bitmap: Bitmap): Bitmap {
        val bounds = Rect(bitmap.width, bitmap.height, 0, 0)
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 40) bounds.union(x, y, x + 1, y + 1)
            }
        }
        if (bounds.left >= bounds.right || bounds.top >= bounds.bottom) return bitmap
        return Bitmap.createBitmap(bitmap, bounds.left, bounds.top, bounds.width(), bounds.height())
    }

    /** Removes the white that is connected to the edge, keeping white inside the symbol. */
    private fun clearWhite(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val seen = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        fun visit(i: Int) {
            if (!seen[i] && (Color.alpha(pixels[i]) < 250 || isWhite(pixels[i]))) {
                seen[i] = true
                queue.add(i)
            }
        }
        for (x in 0 until w) {
            visit(x)
            visit((h - 1) * w + x)
        }
        for (y in 0 until h) {
            visit(y * w)
            visit(y * w + w - 1)
        }
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            pixels[i] = Color.TRANSPARENT
            if (i % w > 0) visit(i - 1)
            if (i % w < w - 1) visit(i + 1)
            if (i >= w) visit(i - w)
            if (i < w * (h - 1)) visit(i + w)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
