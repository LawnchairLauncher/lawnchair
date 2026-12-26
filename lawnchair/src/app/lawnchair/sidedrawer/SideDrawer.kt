package app.lawnchair.sidedrawer

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.UserManager
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.util.repeatOnAttached
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DropTarget
import com.android.launcher3.Insettable
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.compat.AlphabeticIndexCompat
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.touch.ItemClickHandler
import com.android.launcher3.touch.ItemLongClickListener
import com.android.launcher3.util.Themes
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The side drawer: every app in alphabetical order, in a panel that slides in from the left or
 * right screen edge. It's opened by the "Open side drawer" gesture action, from the edge an edge
 * swipe started at (see [app.lawnchair.gestures.EdgeSwipeTouchController]). Tap an app to open it,
 * long-press it for its options or to drag it to the home screen, drag along the letter strip to jump between sections, and tap outside the panel or press back to
 * close it. Apps hidden from the app drawer are left out here too. Its width and the letter strip's
 * layout are set under Settings > Gestures > Side drawer.
 */
@SuppressLint("ViewConstructor")
class SideDrawer private constructor(
    private val launcher: Launcher,
    private val fromLeft: Boolean,
) : AbstractFloatingView(launcher, null),
    Insettable {

    private val density = resources.displayMetrics.density
    private val prefs = PreferenceManager2.getInstance(launcher)
    private val widthMode = prefs.sideDrawerWidth.firstCached()
    private val customWidthDp = prefs.sideDrawerCustomWidth.firstCached()
    private val lettersAtEdge = prefs.sideDrawerLettersAtEdge.firstCached()
    private var panelWidth = standardWidth()
    private var horizontalInsets = 0
    private var currentRows: List<Row> = emptyList()
    private val textColor = Themes.getAttrColor(launcher, R.attr.popupTextColor)
    private val accentColor = Themes.getColorAccent(launcher)

    private val panel = LinearLayout(launcher)
    private val list = RecyclerView(launcher)
    private val strip = LetterStrip(launcher, textColor, accentColor, prefs.sideDrawerLettersFullHeight.firstCached())
    private val scrim = ColorDrawable(SCRIM_COLOR)
    private val adapter = AppListAdapter()
    private var animator: ValueAnimator? = null

    // Keeps the open drawer current when apps change, e.g. installs or the work profile pausing.
    private val appsUpdateListener = AllAppsStore.OnUpdateListener { updateRows() }

    init {
        layoutParams = BaseDragLayer.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        orientation = HORIZONTAL
        // The edges are physical left/right, not start/end.
        gravity = if (fromLeft) Gravity.LEFT else Gravity.RIGHT
        scrim.alpha = 0
        background = scrim

        list.layoutManager = LinearLayoutManager(launcher)
        list.adapter = adapter
        list.clipToPadding = false
        list.setPadding(0, dp(8f), 0, dp(8f))
        updateRows()
        // Hiding or showing an app in settings changes the list while the drawer is open too. The
        // first value is applied as well: it can be newer than the cached one the rows started from.
        repeatOnAttached {
            prefs.hiddenApps.get().onEach { updateRows(it) }.launchIn(this)
        }
        strip.onSectionSelected = { position ->
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        }

        panel.orientation = HORIZONTAL
        panel.background = panelBackground()
        panel.clipToOutline = true
        // The letter strip sits on the inner side, towards the middle of the screen, or next to the
        // screen edge if set. A horizontal LinearLayout lays out its children from the right in
        // RTL, so the order follows that.
        val listParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
        val stripParams = LinearLayout.LayoutParams(dp(STRIP_WIDTH_DP), MATCH_PARENT)
        if ((fromLeft != Utilities.isRtl(resources)) != lettersAtEdge) {
            panel.addView(list, listParams)
            panel.addView(strip, stripParams)
        } else {
            panel.addView(strip, stripParams)
            panel.addView(list, listParams)
        }
        addView(panel, LayoutParams(panelWidth, MATCH_PARENT))
    }

    override fun setInsets(insets: Rect) {
        horizontalInsets = insets.left + insets.right
        setPanelWidth(widthFor(currentRows))
        panel.setPadding(0, insets.top, 0, insets.bottom)
        (panel.layoutParams as MarginLayoutParams).apply {
            leftMargin = if (fromLeft) insets.left else 0
            rightMargin = if (fromLeft) 0 else insets.right
        }
        // Keep the last apps clear of the navigation buttons, which can sit below the launcher's
        // bottom inset (see bottomBarHeight).
        val extraBottom = max(0, bottomBarHeight() - insets.bottom)
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, dp(8f) + extraBottom)
        // The letter strip lays out and maps touches within its padding; keep it clear too.
        strip.setPadding(strip.paddingLeft, strip.paddingTop, strip.paddingRight, extraBottom)
        panel.requestLayout()
    }

    /**
     * Height of whatever draws over the bottom of the screen: on large screens the launcher drops
     * the navigation bar inset, expecting its taskbar there, so read the window's own inset too.
     */
    private fun bottomBarHeight(): Int {
        val grid = launcher.deviceProfile
        val taskbar = if (grid.isTaskbarPresent && !grid.deviceProperties.isGestureMode) grid.taskbarProfile.height else 0
        val navBar = if (Utilities.ATLEAST_R) {
            launcher.window?.decorView?.rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
        } else {
            0
        }
        return max(taskbar, navBar)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        launcher.appsView.appsStore.addUpdateListener(appsUpdateListener)
    }

    override fun onDetachedFromWindow() {
        launcher.appsView.appsStore.removeUpdateListener(appsUpdateListener)
        super.onDetachedFromWindow()
    }

    private fun updateRows(hiddenApps: Set<String> = prefs.hiddenApps.firstCached()) {
        val rows = loadRows(hiddenApps)
        currentRows = rows
        adapter.setRows(rows)
        strip.setSections(rows.mapIndexedNotNull { index, row -> (row as? Row.Header)?.let { it.letter to index } })
        setPanelWidth(widthFor(rows))
    }

    private fun setPanelWidth(width: Int) {
        if (width == panelWidth) return
        panelWidth = width
        panel.layoutParams?.let {
            it.width = width
            panel.requestLayout()
        }
    }

    private fun standardWidth() = min((screenWidth() * MAX_WIDTH_FRACTION).roundToInt(), dp(MAX_WIDTH_DP))

    private fun widthFor(rows: List<Row>): Int {
        // Leave room beside the panel to tap and close it, within the system bars.
        val maxWidth = ((screenWidth() - horizontalInsets) * MAX_SET_WIDTH_FRACTION).roundToInt()
        return when (widthMode) {
            SideDrawerWidth.STANDARD -> standardWidth()

            SideDrawerWidth.CUSTOM -> min(dp(customWidthDp.toFloat()), maxWidth)

            SideDrawerWidth.FIT -> {
                // Measure with a label like the rows' own, so the theme's font is used.
                val labelPaint = createLabelView().paint
                val longestLabel = rows.maxOfOrNull { row ->
                    (row as? Row.App)?.info?.title?.let { labelPaint.measureText(it, 0, it.length) } ?: 0f
                } ?: 0f
                val rest = ROW_PADDING_START_DP + ICON_SIZE_DP + LABEL_MARGIN_DP + ROW_PADDING_END_DP + STRIP_WIDTH_DP
                (dp(rest) + ceil(longestLabel).toInt()).coerceIn(min(dp(MIN_WIDTH_DP), maxWidth), maxWidth)
            }
        }
    }

    private fun screenWidth() = resources.displayMetrics.widthPixels

    private fun loadRows(hiddenApps: Set<String>): List<Row> {
        val userCache = UserCache.INSTANCE.get(launcher)
        val userManager = launcher.getSystemService(UserManager::class.java)
        val index = AlphabeticIndexCompat(launcher)
        return launcher.appsView.appsStore.apps
            .filter { app ->
                // Like the app drawer's main list: no Private Space apps, and no work apps while
                // the work profile is paused.
                val user = userCache.getUserInfo(app.user)
                app.toComponentKey().toString() !in hiddenApps &&
                    !user.isPrivate &&
                    !(user.isWork && userManager?.isQuietModeEnabled(app.user) == true)
            }
            .sortedWith(AppInfoComparator(launcher))
            // Grouping keeps each section in one block even where the collation order and the
            // section index disagree (some locales).
            .groupBy { app -> app.sectionName.ifEmpty { index.computeSectionName(app.title ?: "") } }
            .flatMap { (section, apps) -> listOf(Row.Header(section)) + apps.map { Row.App(it) } }
    }

    private fun panelBackground() = GradientDrawable().apply {
        setColor(Themes.getAttrColor(launcher, R.attr.popupColorPrimary))
        // Round only the inner corners; the outer side is flush with the screen edge.
        val r = Themes.getDialogCornerRadius(launcher)
        cornerRadii = if (fromLeft) {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        } else {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        }
    }

    private fun open() {
        // Open before it's added: adding it makes the launcher re-check whether back is handled.
        mIsOpen = true
        launcher.dragLayer.addView(this)
        panel.translationX = offscreenTranslation()
        animateTo(open = true) {}
    }

    private fun offscreenTranslation() = (if (fromLeft) -1 else 1) * (panelWidth + dp(OFFSCREEN_EXTRA_DP)).toFloat()

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        if (animate) {
            animateTo(open = false) { removeFromDragLayer() }
        } else {
            animator?.cancel()
            removeFromDragLayer()
        }
    }

    private fun animateTo(open: Boolean, onEnd: () -> Unit) {
        animator?.cancel()
        val offscreen = offscreenTranslation()
        val from = if (open) 0f else 1f - panel.translationX / offscreen
        animator = ValueAnimator.ofFloat(from, if (open) 1f else 0f).apply {
            duration = ANIMATION_DURATION
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val progress = it.animatedValue as Float
                panel.translationX = (1f - progress) * offscreen
                scrim.alpha = (progress * 255).roundToInt()
            }
            doOnEnd { onEnd() }
            start()
        }
    }

    private fun removeFromDragLayer() {
        launcher.dragLayer.removeView(this)
    }

    override fun isOfType(type: Int) = (type and TYPE_SIDE_DRAWER) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        // A touch outside the panel closes the drawer.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !launcher.dragLayer.isEventOverView(panel, ev)) {
            close(true)
            return true
        }
        return false
    }

    private fun launch(iconView: View) {
        // The launcher's own click handling (promise and archived apps, launch animation from the icon).
        ItemClickHandler.INSTANCE.onClick(iconView)
        close(true)
    }

    /**
     * Long-press, as on an app drawer icon: shows the app's options, and turns into a drag once
     * the finger moves, which closes the drawer so the app can be dropped on the home screen.
     */
    private fun startDrag(iconView: BubbleTextView): Boolean {
        iconView.cancelLongPress()
        if (!ItemLongClickListener.canStartDrag(launcher) || launcher.workspace.isSwitchingState) return false
        val dragController = launcher.dragController
        val listener = object : DragController.DragListener {
            override fun onDragStart(dragObject: DropTarget.DragObject, options: DragOptions) {
                close(true)
            }

            override fun onDragEnd() {
                dragController.removeDragListener(this)
            }
        }
        dragController.addDragListener(listener)
        launcher.workspace.beginDragShared(iconView, launcher.appsView, DragOptions())
        // With Lock home screen on, only the options popup shows and no drag starts, so the
        // listener would never hear of an end; it's dropped right away then.
        if (!dragController.isDragging) dragController.removeDragListener(listener)
        return true
    }

    private fun dp(value: Float) = (value * density).roundToInt()

    private sealed interface Row {
        data class Header(val letter: String) : Row
        data class App(val info: AppInfo) : Row
    }

    private inner class AppListAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun setRows(rows: List<Row>) {
            this.rows = rows
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) VIEW_TYPE_HEADER else VIEW_TYPE_APP

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = if (viewType == VIEW_TYPE_HEADER) createHeaderView() else createAppView()
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.letter

                is Row.App -> {
                    val itemView = holder.itemView as LinearLayout
                    val iconView = itemView.getChildAt(0) as BubbleTextView
                    iconView.applyFromApplicationInfo(row.info)
                    iconView.setTextVisibility(false)
                    (itemView.getChildAt(1) as TextView).text = row.info.title
                    itemView.contentDescription = row.info.contentDescription ?: row.info.title
                    itemView.setOnClickListener { launch(iconView) }
                    iconView.setOnClickListener { launch(iconView) }
                    itemView.setOnLongClickListener { startDrag(iconView) }
                    iconView.setOnLongClickListener { startDrag(iconView) }
                }
            }
        }

        private fun createHeaderView() = TextView(launcher).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            setPadding(dp(20f), dp(12f), dp(16f), dp(4f))
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
        }

        private fun createAppView() = LinearLayout(launcher).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, dp(ROW_HEIGHT_DP))
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(ROW_PADDING_START_DP), 0, dp(ROW_PADDING_END_DP), 0)
            isClickable = true
            isFocusable = true
            background = Themes.getAttrDrawable(launcher, android.R.attr.selectableItemBackground)
            addView(
                LayoutInflater.from(launcher).inflate(R.layout.side_drawer_icon, this, false),
                LinearLayout.LayoutParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)),
            )
            addView(
                createLabelView(),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(LABEL_MARGIN_DP) },
            )
        }
    }

    private fun createLabelView() = TextView(launcher).apply {
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LABEL_TEXT_SIZE_SP)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /**
     * The A-Z strip: touch or drag along it to jump to a section of the app list. The letters are
     * grouped in the middle, or spread over the full height with [spreadFullHeight]. Each letter is
     * also an accessibility item, so TalkBack and keyboard users can jump with it too.
     */
    @SuppressLint("ViewConstructor")
    private class LetterStrip(
        context: Context,
        textColor: Int,
        private val accentColor: Int,
        private val spreadFullHeight: Boolean,
    ) : View(context) {

        private val maxLetterHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 22f, resources.displayMetrics)
        private val letterTextSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = letterTextSize
            color = textColor
        }
        private val baseColor = textColor
        private var sections: List<Pair<String, Int>> = emptyList()
        private var selected = -1

        var onSectionSelected: ((Int) -> Unit)? = null

        private val accessibilityHelper = object : ExploreByTouchHelper(this) {
            override fun getVirtualViewAt(x: Float, y: Float): Int = indexAt(y) ?: INVALID_ID

            override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
                virtualViewIds.addAll(sections.indices)
            }

            override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
                node.contentDescription = sections.getOrNull(virtualViewId)?.first.orEmpty()
                node.isClickable = true
                node.isFocusable = true
                node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK)
                @Suppress("DEPRECATION")
                node.setBoundsInParent(letterBounds(virtualViewId))
            }

            override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || virtualViewId !in sections.indices) return false
                onSectionSelected?.invoke(sections[virtualViewId].second)
                sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                return true
            }

            // Highlight the letter that has keyboard focus.
            override fun onVirtualViewKeyboardFocusChanged(virtualViewId: Int, hasFocus: Boolean) {
                selected = if (hasFocus) virtualViewId else -1
                invalidate()
            }
        }

        init {
            ViewCompat.setAccessibilityDelegate(this, accessibilityHelper)
            isFocusable = true
        }

        fun setSections(sections: List<Pair<String, Int>>) {
            this.sections = sections
            // Section rows can move when apps change; let the next touch jump again.
            selected = -1
            accessibilityHelper.invalidateRoot()
            invalidate()
        }

        private fun indexAt(y: Float): Int? = if (sections.isEmpty()) null else ((y - firstLetterTop) / letterHeight).toInt().coerceIn(0, sections.lastIndex)

        private fun letterBounds(index: Int): Rect {
            val top = firstLetterTop + letterHeight * index
            return Rect(0, top.toInt(), width, (top + letterHeight).toInt())
        }

        override fun dispatchHoverEvent(event: MotionEvent): Boolean = accessibilityHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

        override fun dispatchKeyEvent(event: KeyEvent): Boolean = accessibilityHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            accessibilityHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        }

        private val letterHeight: Float get() {
            if (sections.isEmpty()) return 0f
            val evenShare = (height - paddingTop - paddingBottom).toFloat() / sections.size
            return if (spreadFullHeight) evenShare else min(maxLetterHeight, evenShare)
        }

        private val firstLetterTop get() = paddingTop + (height - paddingTop - paddingBottom - letterHeight * sections.size) / 2f

        override fun onDraw(canvas: Canvas) {
            val step = letterHeight
            val top = firstLetterTop
            // Shrink the letters when there isn't room for all of them (e.g. in landscape).
            paint.textSize = min(letterTextSize, step * 0.85f)
            val baselineOffset = (step - paint.descent() - paint.ascent()) / 2f
            sections.forEachIndexed { i, (letter, _) ->
                paint.color = if (i == selected) accentColor else baseColor
                paint.isFakeBoldText = i == selected
                canvas.drawText(letter, width / 2f, top + step * i + baselineOffset, paint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (sections.isEmpty()) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    val index = indexAt(event.y) ?: return true
                    if (index != selected) {
                        selected = index
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSectionSelected?.invoke(sections[index].second)
                        invalidate()
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    selected = -1
                    invalidate()
                }
            }
            return true
        }
    }

    companion object {
        private const val MAX_WIDTH_FRACTION = 0.8f
        private const val MAX_WIDTH_DP = 360f
        private const val MAX_SET_WIDTH_FRACTION = 0.9f
        private const val MIN_WIDTH_DP = 160f
        private const val STRIP_WIDTH_DP = 28f
        private const val ROW_HEIGHT_DP = 56f
        private const val ROW_PADDING_START_DP = 16f
        private const val ROW_PADDING_END_DP = 12f
        private const val ICON_SIZE_DP = 40f
        private const val LABEL_MARGIN_DP = 16f
        private const val LABEL_TEXT_SIZE_SP = 16f
        private const val OFFSCREEN_EXTRA_DP = 48f
        private const val ANIMATION_DURATION = 250L
        private val SCRIM_COLOR = Color.argb(0x66, 0, 0, 0)

        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_APP = 1

        /** Opens the side drawer, sliding in from the left or right edge, unless it's already open. */
        @JvmStatic
        fun show(launcher: Launcher, fromLeft: Boolean) {
            if (getOpenView<SideDrawer>(launcher, TYPE_SIDE_DRAWER) != null) return
            closeAllOpenViews(launcher)
            SideDrawer(launcher, fromLeft).open()
        }
    }
}
