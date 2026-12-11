package app.lawnchair

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import androidx.core.content.edit
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.widget.util.WidgetSizes
import javax.inject.Inject
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.plus

@LauncherAppSingleton
class HeadlessWidgetsManager @Inject constructor(
    @ApplicationContext private val context: Context,
) : SafeCloseable {

    private val scope = MainScope() + CoroutineName("HeadlessWidgetsManager")
    private val prefs = LauncherPrefs.getDevicePrefs(context)
    private val widgetManager = AppWidgetManager.getInstance(context)
    private val host = HeadlessAppWidgetHost(context)
    private val widgetsMap = mutableMapOf<String, Widget>()

    init {
        host.startListening()
    }

    @Synchronized
    fun getWidget(info: AppWidgetProviderInfo, prefKey: String): Widget {
        val existing = widgetsMap[prefKey]
        if (existing != null && existing.info.provider == info.provider) {
            return existing
        }

        return Widget(this, info, prefKey).also {
            widgetsMap[prefKey] = it
        }
    }

    fun subscribeUpdates(info: AppWidgetProviderInfo, prefKey: String): Flow<AppWidgetHostView> {
        val widget = getWidget(info, prefKey)
        if (!widget.isBound) {
            return emptyFlow()
        }
        return widget.updates
    }

    override fun close() {
        scope.cancel()
        host.stopListening()
        widgetsMap.clear()
    }

    private class HeadlessAppWidgetHost(context: Context) : AppWidgetHost(context, 1028) {

        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo?,
        ): AppWidgetHostView {
            return HeadlessAppWidgetHostView(context)
        }
    }

    @SuppressLint("ViewConstructor")
    private class HeadlessAppWidgetHostView(context: Context) : AppWidgetHostView(context) {

        var updateCallback: ((view: AppWidgetHostView) -> Unit)? = null

        override fun updateAppWidget(remoteViews: RemoteViews?) {
            super.updateAppWidget(remoteViews)

            updateCallback?.invoke(this)
        }
    }

    class Widget internal constructor(
        private val manager: HeadlessWidgetsManager,
        val info: AppWidgetProviderInfo,
        private val prefKey: String,
    ) {

        private var widgetId = manager.prefs.getInt(prefKey, -1)
        val isBound: Boolean
            get() = widgetId > -1 && manager.widgetManager.getAppWidgetInfo(widgetId)?.provider == info.provider
        val updates = callbackFlow {
            val view = manager.host.createView(manager.context, widgetId, info) as HeadlessAppWidgetHostView
            trySend(view)
            view.updateCallback = { trySend(it) }
            awaitClose { view.updateCallback = null }
        }
            .onStart { if (!isBound) throw WidgetNotBoundException() }
            .shareIn(
                manager.scope,
                SharingStarted.WhileSubscribed(),
                replay = 1,
            )

        init {
            bind()
        }

        fun bind() {
            if (!isBound) {
                if (widgetId > -1) {
                    manager.host.deleteAppWidgetId(widgetId)
                }

                widgetId = manager.host.allocateAppWidgetId()
                manager.widgetManager.bindAppWidgetIdIfAllowed(
                    widgetId,
                    info.profile,
                    info.provider,
                    createWidgetOptions(),
                )
            }

            manager.prefs.edit { putInt(prefKey, widgetId) }
        }

        fun getBindIntent() = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, createWidgetOptions())

        private fun createWidgetOptions(): Bundle {
            val idp = LauncherAppState.getIDP(manager.context)
            return WidgetSizes.getWidgetSizeOptions(manager.context, info.provider, idp.numColumns, 1).apply {
                putString("attached-launcher-identifier", manager.context.packageName)
                putBoolean("com.google.android.apps.gsa.widget.PREINSTALLED", true)
            }
        }
    }

    private class WidgetNotBoundException : RuntimeException()

    companion object {

        val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getHeadlessWidgetsManager)
    }
}
