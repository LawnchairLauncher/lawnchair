package app.lawnchair.factory

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import app.lawnchair.LawnchairApp
import com.android.internal.annotations.Keep
import com.android.launcher3.Utilities
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherWidgetHolder
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.util.function.Consumer

class LawnchairWidgetHolder @AssistedInject constructor(
    @Assisted("UI_CONTEXT") context: Context,
) : LauncherWidgetHolder(context) {

    override fun recycleExistingView(view: LauncherAppWidgetHostView): LauncherAppWidgetHostView {
        val attached = super.recycleExistingView(view)
        if (attached !== view) {
            attached.tag = view.tag
            attached.isFocusable = view.isFocusable
            attached.onFocusChangeListener = view.onFocusChangeListener
        }
        return attached
    }

    @Keep
    @AssistedFactory
    interface Factory : WidgetHolderFactory {
        override fun newInstance(@Assisted("UI_CONTEXT") context: Context): LauncherWidgetHolder
    }
}
