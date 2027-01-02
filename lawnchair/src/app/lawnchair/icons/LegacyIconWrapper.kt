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
        var fill = tile
        if (tile && main != null) background = main

        val whiteTile = tile && isWhite(source.getPixel(x, height / 2))
        if (replaceWhite && main != null && (whiteTile || isWhite(background))) {
            background = lighten(main)
            if (whiteTile) {
                source = clearWhite(source)
                fill = false
            }
        } else if (whiteTile) {
            background = Color.WHITE
        }

        // Values from Lawnchair 2.0: a tile fills the visible area (0.4667 * 1.44 of the
        // canvas), other icons are sized by their area and shrunk to 0.4667 of the canvas.
        val scaled = if (fill) {
            VISIBLE * 1.008f / minOf(source.width, source.height)
        } else {
            VISIBLE * 0.7f * areaScale(source) / maxOf(source.width, source.height)
        }
        val w = source.width * scaled
        val h = source.height * scaled
        val foreground = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val target = RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2)
        Canvas(foreground).drawBitmap(source, null, target, null)

        return AdaptiveIconDrawable(
            ColorDrawable(background),
            BitmapDrawable(context.resources, foreground),
        )
    }

    /** Approximates Launcher3's IconNormalizer: denser shapes are drawn a little smaller. */
    private fun areaScale(bitmap: Bitmap): Float {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val side = maxOf(bitmap.width, bitmap.height).toFloat()
        val area = pixels.count { Color.alpha(it) > 40 } / (side * side)
        if (area <= 0f) return 1f
        return kotlin.math.sqrt(0.655f / area).coerceAtMost(1f)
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
