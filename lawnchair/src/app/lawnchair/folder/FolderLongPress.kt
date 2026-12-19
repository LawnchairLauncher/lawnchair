package app.lawnchair.folder

import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.lawnchair.override.CustomizeFolderDialog
import app.lawnchair.views.ComposeBottomSheet
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.DropTarget
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.views.OptionsPopupView

/**
 * Home-screen folders aren't [com.android.launcher3.BubbleTextView]s, so a long-press on one
 * can't use the app icon's `PopupContainerWithArrow` options popup. Left unhandled, a folder's
 * long-press falls straight into a drag/reorder with no way to reach its options -- unlike an
 * app icon, where a plain long-press shows a popup and only turns into a drag once the finger
 * moves past a threshold.
 *
 * This builds a lighter options popup (the same [OptionsPopupView] mechanism already used for
 * app-drawer folders) together with a matching [DragOptions.PreDragCondition], so a folder's
 * long-press behaves the same way: show the popup immediately, only start a real drag once the
 * finger moves far enough.
 */
object FolderLongPress {

    fun startLongPressAction(folderIcon: FolderIcon): DragOptions.PreDragCondition? {
        val folderInfo = folderIcon.mInfo
        // App-drawer folders show their own popup via getAllAppsItemLongClickListener and never
        // reach this path; this guard just keeps that behavior unchanged if that ever changes.
        if (folderInfo.container == ItemInfo.NO_ID) return null

        val launcher = Launcher.getLauncher(folderIcon.context)
        val bounds = Rect()
        launcher.dragLayer.getDescendantRectRelativeToSelf(folderIcon, bounds)
        val popup = OptionsPopupView.show<Launcher>(
            launcher,
            RectF(bounds),
            listOf(
                OptionsPopupView.OptionItem(
                    launcher,
                    R.string.action_customize,
                    R.drawable.ic_edit,
                    StatsLogManager.LauncherEvent.IGNORE,
                ) {
                    AbstractFloatingView.closeAllOpenViews(launcher)
                    ComposeBottomSheet.show(
                        context = launcher,
                    ) {
                        var title by remember { mutableStateOf(folderInfo.title?.toString() ?: "") }
                        var coverMode by remember { mutableStateOf(FolderCoverMode.isEnabled(folderInfo)) }
                        val icon = remember(coverMode) {
                            val folderSize = launcher.deviceProfile.folderIconSizePx
                            val outObj = Array<Any?>(1) { null }
                            if (coverMode) {
                                val coverItem = folderIcon.getPreviewItemsOnPage(0).firstOrNull() as? WorkspaceItemInfo
                                coverItem?.newIcon(launcher)
                            } else {
                                Utilities.loadFullDrawableWithoutTheme(launcher, folderInfo, folderSize, folderSize, outObj)
                            }
                        }

                        DisposableEffect(Unit) {
                            onDispose {
                                val newTitle = title.ifEmpty { null }
                                if (newTitle != folderInfo.title?.toString()) {
                                    folderInfo.setTitle(newTitle, launcher.modelWriter)
                                    folderIcon.onTitleChanged(newTitle ?: "")
                                }
                                if (coverMode != FolderCoverMode.isEnabled(folderInfo)) {
                                    folderInfo.setOption(FolderInfo.FLAG_COVER_MODE, coverMode, launcher.modelWriter)
                                    folderIcon.updateCoverMode()
                                }
                            }
                        }

                        CustomizeFolderDialog(
                            icon = {
                                AndroidView(
                                    factory = { context ->
                                        ImageView(context).apply {
                                            scaleType = ImageView.ScaleType.FIT_CENTER
                                        }
                                    },
                                    update = { imageView ->
                                        imageView.setImageDrawable(
                                            if (icon is AdaptiveIconDrawable) {
                                                LayerDrawable(
                                                    arrayOf(
                                                        icon.background,
                                                        icon.foreground,
                                                    ),
                                                )
                                            } else {
                                                icon
                                            },
                                        )
                                    },
                                    modifier = Modifier.size(54.dp),
                                )
                            },
                            title = title,
                            defaultTitle = folderInfo.title?.toString() ?: "",
                            coverMode = coverMode,
                            onTitleChange = { title = it },
                            onCoverModeChange = { coverMode = it },
                        )
                    }
                    true
                },
            ),
            true,
        ) ?: return null

        val threshold = folderIcon.resources.getDimensionPixelSize(R.dimen.deep_shortcuts_start_drag_threshold)
        return object : DragOptions.PreDragCondition {
            override fun shouldStartDrag(distanceDragged: Double) = distanceDragged > threshold

            override fun onPreDragStart(dragObject: DropTarget.DragObject) {
                folderIcon.setIconVisible(false)
            }

            override fun onPreDragEnd(dragObject: DropTarget.DragObject, dragStarted: Boolean) {
                folderIcon.setIconVisible(true)
                if (dragStarted) {
                    popup.close(true)
                } else {
                    folderIcon.visibility = View.VISIBLE
                }
            }
        }
    }
}
