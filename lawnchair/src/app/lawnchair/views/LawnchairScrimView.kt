package app.lawnchair.views

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import app.lawnchair.blur.GlassNoise
import app.lawnchair.blur.GlassSurface
import app.lawnchair.blur.glassConfigFor
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.R
import com.android.launcher3.util.SystemUiController
import com.android.launcher3.util.Themes
import com.android.launcher3.views.ScrimView

class LawnchairScrimView(context: Context, attrs: AttributeSet?) : ScrimView(context, attrs) {

    private var drawerOpacity = 0f

    /** Glass & blur texture over the drawer backdrop, or null when off. */
    private val grainPaint: Paint? = PreferenceManager.getInstance(context)
        .glassConfigFor(GlassSurface.DRAWER)
        ?.takeIf { it.textureIntensity > 0f }
        ?.let { glass ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(GlassNoise.bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                alpha = (glass.textureIntensity.coerceIn(0f, 1f) * 255).toInt()
            }
        }
    private val grainBaseAlpha = grainPaint?.alpha ?: 0

    init {
        val pm = PreferenceManager.getInstance(context)
        pm.drawerOpacity.subscribeValues(this) {
            drawerOpacity = it
        }
        if (grainPaint != null) setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val paint = grainPaint ?: return
        // The scrim color fades in with the drawer. Fade the grain with it.
        val scrimAlpha = Color.alpha(mBackgroundColor)
        if (scrimAlpha == 0) return
        paint.alpha = grainBaseAlpha * scrimAlpha / 255
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    override fun updateSysUiColors() {
        val threshold = STATUS_BAR_COLOR_FORCE_UPDATE_THRESHOLD
        val forceChange = visibility == VISIBLE &&
            alpha > threshold &&
            Color.alpha(mBackgroundColor) / (255f * drawerOpacity) > threshold
        with(systemUiController) {
            if (forceChange) {
                updateUiState(SystemUiController.UI_STATE_SCRIM_VIEW, !isScrimDark)
            } else {
                updateUiState(SystemUiController.UI_STATE_SCRIM_VIEW, 0)
            }
        }
    }

    override fun isScrimDark() = if (drawerOpacity <= 0.3f) {
        !Themes.getAttrBoolean(context, R.attr.isWorkspaceDarkText)
    } else {
        super.isScrimDark()
    }
}
