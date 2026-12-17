package app.lawnchair.ui.preferences.components.reorderable

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lawnchair.ui.preferences.components.controls.ClickablePreference
import app.lawnchair.ui.preferences.components.layout.ExpandAndShrink
import app.lawnchair.ui.preferences.components.layout.PreferenceGroup
import app.lawnchair.ui.preferences.components.layout.PreferenceGroupHeading
import com.android.launcher3.R
import com.android.launcher3.util.MSDLPlayerWrapper
import com.google.android.msdl.data.model.MSDLToken
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableListItemScope

@Composable
fun <T> ReorderablePreferenceGroup(
    label: String?,
    items: List<T>,
    defaultList: List<T>,
    onOrderChange: (List<T>) -> Unit,
    modifier: Modifier = Modifier,
    onSettle: ((List<T>) -> Unit)? = null,
    allowReorder: Boolean = true,
    showReset: Boolean = true,
    itemContent: @Composable ReorderableListItemScope.(
        item: T,
        index: Int,
        isDragging: Boolean,
    ) -> Unit,
) {
    val mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(LocalContext.current)
    var localItems by remember { mutableStateOf(items) }

    LaunchedEffect(items) {
        if (localItems != items) {
            localItems = items
        }
    }

    Column(modifier) {
        PreferenceGroupHeading(
            label,
        )
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Column {
                if (allowReorder) {
                    ReorderableColumn(
                        list = localItems,
                        onSettle = { fromIndex, toIndex ->
                            val newItems = localItems.toMutableList().apply {
                                add(toIndex, removeAt(fromIndex))
                            }.toList()
                            localItems = newItems
                            onOrderChange(newItems)
                            if (onSettle != null) {
                                onSettle(newItems)
                            }
                        },
                        onMove = {
                            mMSDLPlayerWrapper.playToken(MSDLToken.DRAG_INDICATOR_DISCRETE)
                        },
                    ) { index, item, isDragging ->
                        key(item.hashCode()) {
                            ReorderableItem {
                                Column {
                                    ReorderablePreferenceItem(
                                        isDragging = isDragging,
                                        modifier = Modifier
                                            .a11yDrag(
                                                index = index,
                                                items = localItems,
                                                onMoveUp = {
                                                    localItems = it
                                                    onOrderChange(it)
                                                    if (onSettle != null) {
                                                        onSettle(it)
                                                    }
                                                },
                                                onMoveDown = {
                                                    localItems = it
                                                    onOrderChange(it)
                                                    if (onSettle != null) {
                                                        onSettle(it)
                                                    }
                                                },
                                            ),
                                    ) {
                                        itemContent(
                                            item,
                                            index,
                                            isDragging,
                                        )
                                    }

                                    AnimatedVisibility(index != localItems.lastIndex) {
                                        Box(
                                            Modifier
                                                .background(MaterialTheme.colorScheme.surface)
                                                .height(ListItemDefaults.SegmentedGap),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ExpandAndShrink(visible = localItems != defaultList && showReset) {
                        PreferenceGroup {
                            ClickablePreference(label = stringResource(id = R.string.action_reset)) {
                                val resetList = defaultList
                                onOrderChange(resetList)
                                if (onSettle != null) {
                                    onSettle(resetList)
                                }
                            }
                        }
                    }
                } else {
                    localItems.forEachIndexed { index, t ->
                        key(t.hashCode()) {
                            ReorderablePreferenceItem(isDragging = false) {
                                DisabledReorderableListScope.itemContent(t, index, false)
                            }
                            if (index != localItems.lastIndex) {
                                Box(
                                    Modifier
                                        .background(MaterialTheme.colorScheme.surface)
                                        .height(ListItemDefaults.SegmentedGap),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Placeholder object to handle disabled state
 */
private object DisabledReorderableListScope : ReorderableListItemScope {
    override fun Modifier.draggableHandle(
        enabled: Boolean,
        onDragStarted: (startedPosition: Offset) -> Unit,
        onDragStopped: (velocity: Float) -> Unit,
        interactionSource: MutableInteractionSource?,
        dragGestureDetector: DragGestureDetector,
    ): Modifier = this

    override fun Modifier.longPressDraggableHandle(
        enabled: Boolean,
        onDragStarted: (startedPosition: Offset) -> Unit,
        onDragStopped: (velocity: Float) -> Unit,
        interactionSource: MutableInteractionSource?,
    ): Modifier = this
}

fun <T> Modifier.a11yDrag(
    index: Int,
    items: List<T>,
    onMoveUp: (List<T>) -> Unit,
    onMoveDown: (List<T>) -> Unit,
) = this.semantics {
    customActions = listOf(
        CustomAccessibilityAction(
            label = "Move up",
            action = {
                if (index > 0) {
                    onMoveUp(
                        items
                            .toMutableList()
                            .apply {
                                add(index - 1, removeAt(index))
                            },
                    )
                    true
                } else {
                    false
                }
            },
        ),
        CustomAccessibilityAction(
            label = "Move down",
            action = {
                if (index < items.size - 1) {
                    onMoveDown(
                        items.toMutableList()
                            .apply {
                                add(index + 1, removeAt(index))
                            },
                    )
                    true
                } else {
                    false
                }
            },
        ),
    )
}
