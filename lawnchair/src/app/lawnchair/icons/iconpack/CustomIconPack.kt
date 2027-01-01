package app.lawnchair.icons.iconpack

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.util.Xml
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.withTranslation
import app.lawnchair.icons.ClockMetadata
import app.lawnchair.icons.ExtendedBitmapDrawable
import app.lawnchair.icons.picker.IconEntry
import app.lawnchair.icons.picker.IconPickerCategory
import app.lawnchair.icons.picker.IconPickerItem
import app.lawnchair.icons.picker.IconType
import com.android.launcher3.R
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

class CustomIconPack(context: Context, packPackageName: String) : IconPack(context, packPackageName) {

    private val packResources = context.packageManager.getResourcesForApplication(packPackageName)
    private val componentMap = mutableMapOf<ComponentName, IconEntry>()
    private val calendarMap = mutableMapOf<ComponentName, IconEntry>()
    private val clockMap = mutableMapOf<ComponentName, IconEntry>()
    private val clockMetas = mutableMapOf<IconEntry, ClockMetadata>()

    // One icon per app package, for apps whose exact launcher component the pack doesn't list.
    // A package whose components use different icons maps to null: there's no telling which applies.
    private val packageMap = mutableMapOf<String, IconEntry?>()

    // Fallback artwork for apps the pack has no icon for (appfilter's iconback / iconmask /
    // iconupon / scale).
    private var fallbackBack: String? = null
    private var fallbackMask: String? = null
    private var fallbackUpon: String? = null
    private var fallbackScale = 1f

    // Read from the model and icon cache threads as well as the icon picker.
    private val idCache = ConcurrentHashMap<String, Int>()

    override val label = context.packageManager.let { pm ->
        pm.getApplicationInfo(packPackageName, 0).loadLabel(pm).toString()
    }

    init {
        startLoad()
    }

    override fun getIcon(componentName: ComponentName) = componentMap[componentName]
    override fun getCalendar(componentName: ComponentName) = calendarMap[componentName]
    override fun getClock(entry: IconEntry) = clockMetas[entry]
    override fun getIconForPackage(packageName: String) = packageMap[packageName]
    override val hasFallbackArtwork get() = fallbackBack != null || fallbackMask != null || fallbackUpon != null

    override fun getCalendars(): MutableSet<ComponentName> = calendarMap.keys
    override fun getClocks(): MutableSet<ComponentName> = clockMap.keys

    override fun getIcon(iconEntry: IconEntry, iconDpi: Int): Drawable? {
        val id = getDrawableId(iconEntry.name)
        if (id == 0) return null
        return try {
            ExtendedBitmapDrawable.wrap(
                packResources,
                packResources.getDrawableForDensity(id, iconDpi, null),
                true,
            )
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    override fun getFallbackIcon(icon: Drawable, iconDpi: Int): Drawable? {
        val back = fallbackBack?.let { getFallbackDrawable(it, iconDpi) }
        val mask = fallbackMask?.let { getFallbackDrawable(it, iconDpi) }
        val upon = fallbackUpon?.let { getFallbackDrawable(it, iconDpi) }
        val layers = listOfNotNull(back, mask, upon)
        if (layers.isEmpty()) return null
        // The pack's artwork size, capped so an oversized backplate can't blow up memory; packs
        // with only shape/colour drawables (no intrinsic size) get a size for the icon's density.
        val size = (
            layers.maxOf { maxOf(it.intrinsicWidth, it.intrinsicHeight) }.takeIf { it > 0 }
                ?: (FALLBACK_ICON_SIZE_DP * iconDpi / DisplayMetrics.DENSITY_DEFAULT)
            )
            .coerceIn(MIN_FALLBACK_ICON_SIZE, MAX_FALLBACK_ICON_SIZE)

        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        back?.drawFullSize(canvas, size)

        // The app's own icon, scaled down, with the mask cut out of it. In appfilter's convention
        // the mask's opaque pixels mark what to remove (as in ADW, Nova and Lawnchair v2).
        val iconLayer = createBitmap(size, size)
        val iconCanvas = Canvas(iconLayer)
        val iconSize = (size * fallbackScale).roundToInt()
        val inset = (size - iconSize) / 2
        // Bounds at 0,0 plus a translation: framework adaptive icons draw wrongly with offset bounds.
        icon.setBounds(0, 0, iconSize, iconSize)
        iconCanvas.withTranslation(inset.toFloat(), inset.toFloat()) { icon.draw(this) }
        if (mask != null) {
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            }
            iconCanvas.drawBitmap(mask.toBitmap(size, size), 0f, 0f, maskPaint)
        }
        canvas.drawBitmap(iconLayer, 0f, 0f, null)
        iconLayer.recycle()

        upon?.drawFullSize(canvas, size)
        // Flagged as an icon pack icon, so it's sized and left unshaped exactly like the pack's own.
        return ExtendedBitmapDrawable(packResources, bitmap, true)
    }

    private fun getFallbackDrawable(name: String, iconDpi: Int): Drawable? {
        val id = getDrawableId(name)
        if (id == 0) return null
        return try {
            packResources.getDrawableForDensity(id, iconDpi, null)
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    private fun Drawable.drawFullSize(canvas: Canvas, size: Int) {
        setBounds(0, 0, size, size)
        draw(canvas)
    }

    fun createFromExternalPicker(icon: Intent.ShortcutIconResource): IconPickerItem? {
        @SuppressLint("DiscouragedApi")
        val id = packResources.getIdentifier(icon.resourceName, null, null)
        if (id == 0) return null
        val simpleName = packResources.getResourceEntryName(id)
        return IconPickerItem(packPackageName, simpleName, simpleName, IconType.Normal)
    }

    override fun loadInternal() {
        val parseXml = getXml("appfilter") ?: return
        val compStart = "ComponentInfo{"
        val compStartLength = compStart.length
        val compEnd = "}"
        val compEndLength = compEnd.length
        try {
            while (parseXml.next() != XmlPullParser.END_DOCUMENT) {
                if (parseXml.eventType != XmlPullParser.START_TAG) continue
                val name = parseXml.name
                val isCalendar = name == "calendar"
                when (name) {
                    "item", "calendar" -> {
                        var componentName: String? = parseXml["component"]
                        val drawableName = parseXml[if (isCalendar) "prefix" else "drawable"]
                        if (componentName != null && drawableName != null) {
                            if (componentName.startsWith(compStart) && componentName.endsWith(compEnd)) {
                                componentName = componentName.substring(compStartLength, componentName.length - compEndLength)
                            }
                            val parsed = ComponentName.unflattenFromString(componentName)
                            if (parsed != null) {
                                if (isCalendar) {
                                    calendarMap[parsed] = IconEntry(packPackageName, drawableName, IconType.Calendar)
                                } else {
                                    val entry = IconEntry(packPackageName, drawableName, IconType.Normal)
                                    componentMap[parsed] = entry
                                }
                            }
                        }
                    }

                    "iconback" -> fallbackBack = parseXml["img1"] ?: fallbackBack

                    "iconmask" -> fallbackMask = parseXml["img1"] ?: fallbackMask

                    "iconupon" -> fallbackUpon = parseXml["img1"] ?: fallbackUpon

                    "scale" -> parseXml["factor"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.let {
                        fallbackScale = it.coerceIn(0.1f, 1f)
                    }

                    "dynamic-clock" -> {
                        val drawableName = parseXml["drawable"]
                        if (drawableName != null) {
                            if (parseXml is XmlResourceParser) {
                                clockMetas[IconEntry(packPackageName, drawableName, IconType.Normal)] = ClockMetadata(
                                    parseXml.getAttributeIntValue(null, "hourLayerIndex", -1),
                                    parseXml.getAttributeIntValue(null, "minuteLayerIndex", -1),
                                    parseXml.getAttributeIntValue(null, "secondLayerIndex", -1),
                                    parseXml.getAttributeIntValue(null, "defaultHour", 0),
                                    parseXml.getAttributeIntValue(null, "defaultMinute", 0),
                                    parseXml.getAttributeIntValue(null, "defaultSecond", 0),
                                )
                            }
                        }
                    }
                }
            }
            componentMap.forEach { (componentName, iconEntry) ->
                if (clockMetas.containsKey(iconEntry)) {
                    clockMap[componentName] = iconEntry
                }
            }
            // Index the final mappings by app: an app whose listed activities all use one icon gets
            // it for any activity; one with different icons is ambiguous (null).
            componentMap.entries
                .groupBy({ it.key.packageName }, { it.value })
                .forEach { (packageName, entries) ->
                    val first = entries.first()
                    packageMap[packageName] = first.takeIf { entries.all { it.name == first.name } }
                }
        } catch (e: PackageManager.NameNotFoundException) {
            e.printStackTrace()
        } catch (e: XmlPullParserException) {
            e.printStackTrace()
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: IllegalStateException) {
            e.printStackTrace()
        }
    }

    override fun getAllIcons(): Flow<List<IconPickerCategory>> = flow {
        load()

        val result = mutableListOf<IconPickerCategory>()

        var currentTitle: String? = null
        val currentItems = mutableListOf<IconPickerItem>()

        suspend fun endCategory() {
            if (currentItems.isEmpty()) return
            val title = currentTitle ?: context.getString(R.string.icon_picker_default_category)
            result.add(IconPickerCategory(title, ArrayList(currentItems)))
            currentTitle = null
            currentItems.clear()
            emit(ArrayList(result))
        }

        val parser = getXml("drawable")
        while (parser != null && parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "category" -> {
                    val title = parser["title"] ?: continue
                    endCategory()
                    currentTitle = title
                }

                "item" -> {
                    val drawableName = parser["drawable"] ?: continue
                    val resId = getDrawableId(drawableName)
                    if (resId != 0) {
                        val item = IconPickerItem(packPackageName, drawableName, drawableName, IconType.Normal)
                        currentItems.add(item)
                    }
                }
            }
        }
        endCategory()
    }.flowOn(Dispatchers.IO)

    @SuppressLint("DiscouragedApi")
    private fun getDrawableId(name: String) = idCache.getOrPut(name) {
        packResources.getIdentifier(name, "drawable", packPackageName)
    }

    private fun getXml(name: String): XmlPullParser? {
        val res: Resources
        try {
            res = context.packageManager.getResourcesForApplication(packPackageName)
            @SuppressLint("DiscouragedApi")
            val resourceId = res.getIdentifier(name, "xml", packPackageName)
            return if (0 != resourceId) {
                context.packageManager.getXml(packPackageName, resourceId, null)
            } else {
                val factory = XmlPullParserFactory.newInstance()
                val parser = factory.newPullParser()
                parser.setInput(res.assets.open("$name.xml"), Xml.Encoding.UTF_8.toString())
                parser
            }
        } catch (_: PackageManager.NameNotFoundException) {
        } catch (_: IOException) {
        } catch (_: XmlPullParserException) {
        }
        return null
    }
}

private operator fun XmlPullParser.get(key: String): String? = this.getAttributeValue(null, key)

/** Fallback icon size (dp) when the pack's fallback artwork has no intrinsic size. */
private const val FALLBACK_ICON_SIZE_DP = 64

/** Bounds for the fallback icon bitmap size, in pixels. */
private const val MIN_FALLBACK_ICON_SIZE = 48
private const val MAX_FALLBACK_ICON_SIZE = 512
