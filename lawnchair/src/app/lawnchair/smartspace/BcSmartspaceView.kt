package app.lawnchair.smartspace

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.viewpager.widget.ViewPager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.smartspace.model.SmartspaceDisplayMode
import app.lawnchair.smartspace.model.SmartspaceTarget
import app.lawnchair.smartspace.provider.SmartspaceProvider
import app.lawnchair.util.repeatOnAttached
import com.android.launcher3.R
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

class BcSmartspaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    var previewMode: Boolean = false,
) : FrameLayout(context, attrs) {

    private val provider = SmartspaceProvider.INSTANCE.get(context)
    private val prefs = PreferenceManager2.getInstance(context)

    private lateinit var viewPager: ViewPager
    private lateinit var indicator: PageIndicator

    // Holds every card, one per row, in SmartspaceDisplayMode.STACKED.
    private lateinit var cardStack: LinearLayout

    // Cards on a row of their own, below the pager, in the other modes.
    private lateinit var ownRows: LinearLayout
    private val adapter = CardPagerAdapter(context)
    private var scrollState = ViewPager.SCROLL_STATE_IDLE
    private var pendingUpdate: Update? = null
    private var currentUpdate: Update? = null
    private var runningAnimation: Animator? = null
    private val cardHeight = resources.getDimensionPixelSize(R.dimen.enhanced_smartspace_height)
    private val minSideBySideCardWidth =
        resources.getDimensionPixelSize(R.dimen.smartspace_side_by_side_min_card_width)
    private var sideBySideSlots = 1

    private val displayMode get() = currentUpdate?.mode ?: SmartspaceDisplayMode.SWIPE

    override fun onFinishInflate() {
        super.onFinishInflate()
        viewPager = findViewById<ViewPager>(R.id.smartspace_card_pager)!!
        viewPager.isSaveEnabled = false
        indicator = findViewById<PageIndicator>(R.id.smartspace_page_indicator)!!

        viewPager.addOnPageChangeListener(object : ViewPager.OnPageChangeListener {
            override fun onPageScrolled(
                position: Int,
                positionOffset: Float,
                positionOffsetPixels: Int,
            ) {
                indicator.setPageOffset(position, positionOffset)
            }

            override fun onPageSelected(position: Int) {
            }

            override fun onPageScrollStateChanged(state: Int) {
                scrollState = state
                if (state == 0) {
                    pendingUpdate?.let {
                        pendingUpdate = null
                        onSmartspaceTargetsUpdate(it)
                    }
                }
            }
        })

        cardStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }
        addView(cardStack, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        ownRows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }
        addView(ownRows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val targets = if (previewMode) provider.previewTargets else provider.targets
        repeatOnAttached {
            viewPager.adapter = adapter
            combine(
                targets,
                prefs.smartspaceDisplayMode.get(),
                prefs.smartspaceSideBySideExcludedSources.get(),
                prefs.smartspaceCardOrder.get(),
                prefs.smartspaceOwnRowSources.get(),
            ) { targets, mode, excludedSources, order, ownRowSources ->
                Update(targets, mode, excludedSources, order, ownRowSources)
            }
                .onEach(::onSmartspaceTargetsUpdate)
                .launchIn(this)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = MeasureSpec.getSize(heightMeasureSpec)
        // The height the cards need at full size; shorter widgets scale them down to fit.
        val smartspaceHeight = cardHeight * cardRows().coerceAtLeast(1)
        if (height <= 0 || height >= smartspaceHeight) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            scaleX = 1f
            scaleY = 1f
            return
        }

        val scale = height.toFloat() / smartspaceHeight.toFloat()
        val width = (MeasureSpec.getSize(widthMeasureSpec).toFloat() / scale).roundToInt()
        super.onMeasure(
            makeMeasureSpec(width, EXACTLY),
            makeMeasureSpec(smartspaceHeight, EXACTLY),
        )
        scaleX = scale
        scaleY = scale
        pivotX = 0f
        pivotY = smartspaceHeight.toFloat() / 2f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val slots = ((w - paddingLeft - paddingRight) / minSideBySideCardWidth).coerceIn(1, MAX_SIDE_BY_SIDE_CARDS)
        if (slots == sideBySideSlots) return
        sideBySideSlots = slots
        if (displayMode != SmartspaceDisplayMode.SIDE_BY_SIDE) return
        post { currentUpdate?.let(::onSmartspaceTargetsUpdate) }
    }

    override fun setOnLongClickListener(l: OnLongClickListener?) {
        viewPager.setOnLongClickListener(l)
        cardStack.setOnLongClickListener(l)
    }

    private fun onSmartspaceTargetsUpdate(update: Update) {
        if (adapter.count > 1 && scrollState != ViewPager.SCROLL_STATE_IDLE) {
            pendingUpdate = update
            return
        }
        val modeChanged = update.mode != currentUpdate?.mode
        currentUpdate = update

        // Cards that get a row of their own go below the others, in every mode.
        val (ownRowTargets, sortedTargets) = sortTargets(update.targets, update.order)
            .partition { it.media != null && it.sourceKey in update.ownRowSources }
        val stacked = update.mode == SmartspaceDisplayMode.STACKED
        val ownRowCountBefore = ownRows.childCount
        viewPager.isVisible = !stacked && (sortedTargets.isNotEmpty() || ownRowTargets.isEmpty())
        cardStack.isVisible = stacked
        cardStack.removeAllViews()
        if (stacked) {
            showOwnRows(emptyList())
            adapter.setPages(emptyList())
            indicator.setNumPages(0)
            sortedTargets.forEach {
                cardStack.addView(adapter.createCard(cardStack, it), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, cardHeight))
            }
            ownRowTargets.forEach {
                cardStack.addView(adapter.createMediaCard(cardStack, it), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, cardHeight))
            }
            requestLayout()
            refitWidget()
            return
        }
        showOwnRows(ownRowTargets)
        if (modeChanged || ownRows.childCount != ownRowCountBefore) requestLayout()

        val pages = when (update.mode) {
            SmartspaceDisplayMode.SIDE_BY_SIDE -> sideBySidePages(sortedTargets, update.excludedSources)
            else -> sortedTargets.map { listOf(it) }
        }.toMutableList()
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val currentItem = viewPager.currentItem
        val index = if (isRtl) adapter.count - currentItem else currentItem
        if (isRtl) {
            pages.reverse()
        }

        val oldPage = adapter.getPageViewAtPosition(currentItem)
        adapter.setPages(pages)
        val count = adapter.count
        if (isRtl && count > 0) {
            viewPager.setCurrentItem((count - index).coerceIn(0 until count), false)
        }
        indicator.setNumPages(pages.size)
        oldPage?.let { animateSmartspaceUpdate(it) }
        adapter.notifyDataSetChanged()
        refitWidget()
    }

    /**
     * Sizes the home screen widget this view is in, if any: one row per card when every card is
     * shown, one more per card on a row of its own, otherwise the size the user set (see
     * [SmartspaceWidgetSizer]).
     */
    // Posted by SmartspaceWidgetSizer to try a skipped fit again.
    val refitRunnable = Runnable { refitWidget() }

    fun refitWidget() {
        if (previewMode) return
        val rows = if (displayMode == SmartspaceDisplayMode.STACKED || ownRows.childCount > 0) cardRows() else 0
        post { SmartspaceWidgetSizer.fitRows(this, rows) }
    }

    // The rows of cards shown: one per card when stacked, otherwise the pager plus the own rows.
    private fun cardRows(): Int = if (displayMode == SmartspaceDisplayMode.STACKED) {
        cardStack.childCount
    } else {
        (if (viewPager.isVisible) 1 else 0) + ownRows.childCount
    }

    /** Shows [targets] on rows of their own below the pager, reusing the cards already there. */
    private fun showOwnRows(targets: List<SmartspaceTarget>) {
        while (ownRows.childCount > targets.size) ownRows.removeViewAt(ownRows.childCount - 1)
        targets.forEachIndexed { index, target ->
            val card = ownRows.getChildAt(index) as? SmartspaceMediaCard
            if (card != null) {
                card.bind(target)
            } else {
                ownRows.addView(adapter.createMediaCard(ownRows, target), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, cardHeight))
            }
        }
        val rows = ownRows.childCount
        ownRows.isVisible = rows > 0
        (ownRows.layoutParams as LayoutParams).topMargin = if (viewPager.isVisible) cardHeight else 0
        (viewPager.layoutParams as LayoutParams).gravity = if (rows > 0) Gravity.TOP else Gravity.CENTER
        (indicator.layoutParams as LayoutParams).bottomMargin = rows * cardHeight
    }

    /**
     * Orders the cards by source as the user set (cards without a source, like the setup card,
     * first; sources that are new to the order last), the most relevant first within a source.
     * Until the user sets an order, the most relevant card comes first.
     */
    private fun sortTargets(targets: List<SmartspaceTarget>, order: List<String>): List<SmartspaceTarget> {
        if (order.isEmpty()) return targets.sortedByDescending { it.score }
        val rank = { target: SmartspaceTarget ->
            target.sourceKey?.let { key -> order.indexOf(key).takeIf { it >= 0 } ?: order.size } ?: -1
        }
        return targets.sortedWith(compareBy(rank).thenByDescending { it.score })
    }

    /**
     * Puts the cards from sources that share the bar on one page, as many as fit, where the first
     * of them would be; every other card keeps a page of its own.
     */
    private fun sideBySidePages(
        sortedTargets: List<SmartspaceTarget>,
        excludedSources: Set<String>,
    ): List<List<SmartspaceTarget>> {
        val shared = sortedTargets
            .filter { it.sourceKey != null && it.sourceKey !in excludedSources }
            .take(sideBySideSlots)
        if (shared.size < 2) return sortedTargets.map { listOf(it) }
        return sortedTargets.mapNotNull { target ->
            when {
                target === shared.first() -> shared
                shared.any { it === target } -> null
                else -> listOf(target)
            }
        }
    }

    private fun animateSmartspaceUpdate(oldCard: View) {
        if (runningAnimation != null || oldCard.parent != null) return

        val animParent = viewPager.parent as ViewGroup
        oldCard.measure(makeMeasureSpec(viewPager.width, EXACTLY), makeMeasureSpec(viewPager.height, EXACTLY))
        oldCard.layout(viewPager.left, viewPager.top, viewPager.right, viewPager.bottom)
        val shift = resources.getDimension(R.dimen.enhanced_smartspace_dismiss_margin)
        val animator = AnimatorSet()
        animator.play(
            ObjectAnimator.ofFloat(
                oldCard,
                View.TRANSLATION_Y,
                0f,
                (-viewPager.height).toFloat() - shift,
            ),
        )
        animator.play(ObjectAnimator.ofFloat(oldCard, View.ALPHA, 1f, 0f))
        animator.play(
            ObjectAnimator.ofFloat(
                viewPager,
                View.TRANSLATION_Y,
                viewPager.height.toFloat() + shift,
                0f,
            ),
        )
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) {
                animParent.overlay.add(oldCard)
            }

            override fun onAnimationEnd(animation: Animator) {
                animParent.overlay.remove(oldCard)
                runningAnimation = null
            }
        })
        runningAnimation = animator
        animator.start()
    }

    private data class Update(
        val targets: List<SmartspaceTarget>,
        val mode: SmartspaceDisplayMode,
        val excludedSources: Set<String>,
        val order: List<String>,
        val ownRowSources: Set<String>,
    )

    companion object {
        private const val MAX_SIDE_BY_SIDE_CARDS = 4
    }
}
