package app.lawnchair.override

import app.lawnchair.folder.FolderIconOverride
import app.lawnchair.util.kotlinxJson
import kotlinx.serialization.Serializable

/**
 * LC: the user's own name and icon of a pinned shortcut, kept as JSON in the shortcut's database
 * row (see WorkspaceItemInfo.customization).
 */
@Serializable
data class ShortcutCustomization(
    val title: String? = null,
    val icon: FolderIconOverride? = null,
) {
    val isEmpty get() = title == null && icon == null

    /** The JSON to store, or null when nothing is customized. */
    fun encode(): String? = if (isEmpty) null else kotlinxJson.encodeToString(this)

    companion object {
        fun decode(json: String?): ShortcutCustomization? = json?.let {
            runCatching { kotlinxJson.decodeFromString<ShortcutCustomization>(it) }.getOrNull()
        }
    }
}
