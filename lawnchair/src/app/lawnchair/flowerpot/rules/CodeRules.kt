package app.lawnchair.flowerpot.rules

import android.content.pm.ApplicationInfo
import app.lawnchair.util.hasFlag
import com.android.launcher3.Utilities

sealed class CodeRules(vararg val args: String) {
    abstract fun matches(flags: Int, category: Int): Boolean

    class IsGame(vararg args: String) : CodeRules(*args) {
        override fun matches(flags: Int, category: Int) = flags hasFlag ApplicationInfo.FLAG_IS_GAME
    }

    class Category(vararg args: String) : CodeRules(*args) {
        val category: Int

        init {
            if (args.size != 1) {
                throw IllegalArgumentException("Expected exactly one argument")
            }
            category = when (args[0]) {
                "undefined" -> ApplicationInfo.CATEGORY_UNDEFINED
                "game" -> ApplicationInfo.CATEGORY_GAME
                "audio" -> ApplicationInfo.CATEGORY_AUDIO
                "video" -> ApplicationInfo.CATEGORY_VIDEO
                "image" -> ApplicationInfo.CATEGORY_IMAGE
                "social" -> ApplicationInfo.CATEGORY_SOCIAL
                "news" -> ApplicationInfo.CATEGORY_NEWS
                "maps" -> ApplicationInfo.CATEGORY_MAPS
                "productivity" -> ApplicationInfo.CATEGORY_PRODUCTIVITY
                else -> throw IllegalArgumentException("Expected a known category, got '${args[0]}' instead")
            }
        }

        override fun matches(flags: Int, category: Int) = Utilities.ATLEAST_O && category == this.category
    }

    companion object {
        private val cache = mutableMapOf<Pair<String, Array<out String>>, CodeRules>()
        fun get(name: String, vararg args: String) = cache.getOrPut(Pair(name, args)) {
            when (name) {
                "isGame" -> IsGame(*args)
                "category" -> Category(*args)
                else -> throw IllegalArgumentException("Unknown Code Rule '$name'")
            }
        }
    }
}
