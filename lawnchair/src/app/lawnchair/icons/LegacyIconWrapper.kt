package app.lawnchair.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable

/** Turns an old-style (non-adaptive) icon into an adaptive one so it takes the icon shape. */
object LegacyIconWrapper {
    private const val SIZE = 432
    private const val VISIBLE = 288

    fun wrap(context: Context, icon: Drawable): Drawable {
        if (icon is AdaptiveIconDrawable) return icon

        val source = Bitmap.createBitmap(VISIBLE, VISIBLE, Bitmap.Config.ARGB_8888)
        val oldBounds = icon.copyBounds()
        icon.setBounds(0, 0, VISIBLE, VISIBLE)
        icon.draw(Canvas(source))
        icon.bounds = oldBounds

        val pixels = IntArray(VISIBLE * VISIBLE)
        source.getPixels(pixels, 0, VISIBLE, 0, 0, VISIBLE, VISIBLE)
        val opaque = pixels.filter { Color.alpha(it) > 240 }

        // Most common colour, grouping near-identical shades.
        val dominant = opaque.groupBy { it and 0x00F0F0F0 }.values.maxByOrNull { it.size }
        val mostlyOneColour = dominant != null && dominant.size > opaque.size * 0.45f
        val background = if (mostlyOneColour) dominant!!.first() else Color.WHITE

        // A square icon that already fills its corners needs no padding.
        val inset = VISIBLE / 12
        val far = VISIBLE - 1 - inset
        val fillsSquare = listOf(inset to inset, far to inset, inset to far, far to far)
            .all { (x, y) -> Color.alpha(source.getPixel(x, y)) > 240 }

        val size = VISIBLE * if (fillsSquare) 1f else 0.72f
        val start = (SIZE - size) / 2
        val foreground = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(foreground).drawBitmap(source, null, RectF(start, start, start + size, start + size), null)

        return AdaptiveIconDrawable(
            ColorDrawable(background),
            BitmapDrawable(context.resources, foreground),
        )
    }
}
