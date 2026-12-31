package app.lawnchair.smartspace.model

import androidx.annotation.StringRes
import com.android.launcher3.R
import java.util.Locale

/**
 * The language that dates of the Jewish calendar are written in.
 */
sealed class SmartspaceJewishLanguage(@StringRes val nameResourceId: Int) {

    abstract val locale: Locale

    companion object {

        fun fromString(value: String): SmartspaceJewishLanguage = when (value) {
            "en" -> English
            "he" -> Hebrew
            else -> FollowSystem
        }

        /**
         * @return The list of all language options.
         */
        fun values() = listOf(FollowSystem, English, Hebrew)
    }

    object FollowSystem : SmartspaceJewishLanguage(
        nameResourceId = R.string.smartspace_time_follow_system,
    ) {
        override val locale: Locale get() = Locale.getDefault()
        override fun toString() = "system"
    }

    object English : SmartspaceJewishLanguage(
        nameResourceId = R.string.smartspace_jewish_language_english,
    ) {
        override val locale: Locale = Locale.ENGLISH
        override fun toString() = "en"
    }

    object Hebrew : SmartspaceJewishLanguage(
        nameResourceId = R.string.smartspace_jewish_language_hebrew,
    ) {
        override val locale: Locale = Locale.forLanguageTag("he")
        override fun toString() = "he"
    }
}
