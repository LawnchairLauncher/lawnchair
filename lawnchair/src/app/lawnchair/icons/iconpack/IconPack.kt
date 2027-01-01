package app.lawnchair.icons.iconpack

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import app.lawnchair.icons.ClockMetadata
import app.lawnchair.icons.picker.IconEntry
import app.lawnchair.icons.picker.IconPickerCategory
import app.lawnchair.icons.picker.IconPickerItem
import com.android.launcher3.compat.AlphabeticIndexCompat
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.plus

sealed class IconPack(
    protected val context: Context,
    val packPackageName: String,
) {
    private var waiter: Semaphore? = Semaphore(0)
    private lateinit var deferredLoad: Deferred<Unit>

    abstract val label: String

    private val alphabeticIndexCompat by lazy { AlphabeticIndexCompat(context) }

    protected fun startLoad() {
        deferredLoad = scope.async(Dispatchers.IO) {
            loadInternal()
            waiter?.release()
            waiter = null
        }
    }

    suspend fun load() {
        return deferredLoad.await()
    }

    fun loadBlocking() {
        waiter?.run {
            acquireUninterruptibly()
            release()
        }
    }

    abstract fun getIcon(componentName: ComponentName): IconEntry?
    abstract fun getCalendar(componentName: ComponentName): IconEntry?
    abstract fun getClock(entry: IconEntry): ClockMetadata?

    abstract fun getCalendars(): MutableSet<ComponentName>
    abstract fun getClocks(): MutableSet<ComponentName>

    abstract fun getIcon(iconEntry: IconEntry, iconDpi: Int): Drawable?

    /**
     * An icon the pack has for any activity of [packageName]. Used when it has none for the exact
     * component, e.g. because the app's launcher activity was renamed after the pack was made.
     */
    open fun getIconForPackage(packageName: String): IconEntry? = null

    /**
     * Restyles [icon], the original icon of an app the pack has no icon for, with the pack's own
     * fallback artwork (appfilter's iconback, iconmask, iconupon and scale). Returns null when the
     * pack defines none.
     */
    open fun getFallbackIcon(icon: Drawable, iconDpi: Int): Drawable? = null

    /** Whether the pack defines any fallback artwork for [getFallbackIcon]. */
    open val hasFallbackArtwork: Boolean get() = false

    abstract fun getAllIcons(): Flow<List<IconPickerCategory>>

    protected abstract fun loadInternal()

    protected fun removeDuplicates(items: List<IconPickerItem>): List<IconPickerItem> {
        var previous = ""
        val filtered = ArrayList<IconPickerItem>()
        items.sortedBy { it.drawableName }.forEach {
            if (it.drawableName != previous) {
                previous = it.drawableName
                filtered.add(it)
            }
        }
        return filtered
    }

    protected fun categorize(allItems: List<IconPickerItem>): List<IconPickerCategory> {
        return allItems
            .groupBy { alphabeticIndexCompat.computeSectionName(it.label) }
            .map { (sectionName, items) ->
                IconPickerCategory(
                    title = sectionName,
                    items = items,
                )
            }
            .sortedBy { it.title }
    }

    companion object {
        private val scope = CoroutineScope(Dispatchers.IO) + CoroutineName("IconPack")
    }
}
