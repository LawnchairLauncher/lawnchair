package app.lawnchair.icons

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.Xml
import java.io.IOException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

object ThemedIconCompat {
    const val TAG = "ThemedIconCompat"

    fun getThemedIcon(
        context: Context,
        componentName: ComponentName,
    ): Drawable? {
        val activityInfo = resolveActivityInfo(context, componentName) ?: return null
        return getMonochromeIconResource(context, activityInfo)
    }

    private fun resolveActivityInfo(context: Context, componentName: ComponentName): ActivityInfo? {
        return try {
            context.packageManager.getActivityInfo(
                componentName,
                0,
            )
        } catch (e: PackageManager.NameNotFoundException) {
            // Handle the case where the activity is not found
            null
        }
    }

    private fun getMonochromeIconResource(context: Context, activityInfo: ActivityInfo): Drawable? {
        val iconResource = activityInfo.icon.takeIf { it != 0 } ?: activityInfo.applicationInfo.icon

        if (iconResource == 0) return null

        val resources = try {
            context.packageManager.getResourcesForApplication(activityInfo.packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, e.toString())
            return null
        }
        var xmlParser: XmlResourceParser? = null
        try {
            xmlParser = resources.getXml(iconResource)
            if (!xmlParser.skipToNextTag()) return null

            if (xmlParser.name != "adaptive-icon") {
                return null
            }

            val outerDepth = xmlParser.depth
            while (xmlParser.next() != XmlPullParser.END_DOCUMENT) {
                if (xmlParser.eventType == XmlPullParser.END_TAG && xmlParser.depth <= outerDepth) {
                    break
                }
                if (xmlParser.eventType != XmlPullParser.START_TAG || xmlParser.depth != outerDepth + 1) {
                    continue
                }
                if (xmlParser.name == "monochrome") {
                    return parseMonochromeDrawable(resources, xmlParser)
                }
            }
        } catch (e: Resources.NotFoundException) {
            Log.e(TAG, e.toString())
        } catch (e: IOException) {
            Log.e(TAG, e.toString())
        } catch (e: XmlPullParserException) {
            Log.e(TAG, e.toString())
        } finally {
            xmlParser?.close()
        }

        return null
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun parseMonochromeDrawable(
        resources: Resources,
        xmlParser: XmlResourceParser,
    ): Drawable? {
        val drawableRes = xmlParser.getAttributeResourceValue(
            "http://schemas.android.com/apk/res/android",
            "drawable",
            0,
        )
        if (drawableRes != 0) {
            return resources.getDrawable(drawableRes, null)
        }

        val monochromeDepth = xmlParser.depth
        while (xmlParser.next() != XmlPullParser.END_DOCUMENT) {
            if (xmlParser.eventType == XmlPullParser.END_TAG && xmlParser.depth <= monochromeDepth) {
                return null
            }
            if (xmlParser.eventType == XmlPullParser.START_TAG) {
                return Drawable.createFromXmlInner(
                    resources,
                    xmlParser,
                    Xml.asAttributeSet(xmlParser),
                    null,
                )
            }
        }
        return null
    }
}

fun XmlPullParser.skipToNextTag(): Boolean {
    while (next() != XmlPullParser.END_DOCUMENT) {
        if (eventType == XmlPullParser.START_TAG) return true
    }
    return false
}
