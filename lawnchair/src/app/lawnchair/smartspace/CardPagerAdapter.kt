package app.lawnchair.smartspace

import android.content.Context
import android.util.SparseArray
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.viewpager.widget.PagerAdapter
import app.lawnchair.smartspace.model.SmartspaceTarget
import com.android.launcher3.R
import com.android.launcher3.util.Themes

/**
 * Pages of At a Glance cards. A page usually holds one card; in side-by-side mode one page can
 * hold several, which then share its width.
 */
class CardPagerAdapter(context: Context) : PagerAdapter() {

    private val currentTextColor = Themes.getAttrColor(context, R.attr.workspaceTextColor)
    private val pages = mutableListOf<List<SmartspaceTarget>>()
    private val holders = SparseArray<ViewHolder>()

    fun setPages(newPages: List<List<SmartspaceTarget>>) {
        pages.clear()
        pages.addAll(newPages)
        notifyDataSetChanged()
    }

    override fun instantiateItem(container: ViewGroup, position: Int): ViewHolder {
        val page = pages[position]
        val cards = page.map { createBaseCard(container, getFeatureType(it)) }
        val view = cards.singleOrNull() ?: LinearLayout(container.context).apply {
            orientation = LinearLayout.HORIZONTAL
            cards.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
        }
        val viewHolder = ViewHolder(position, view, cards, page)
        onBindViewHolder(viewHolder)
        container.addView(view)
        holders.put(position, viewHolder)
        return viewHolder
    }

    override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
        val viewHolder = obj as ViewHolder
        container.removeView(viewHolder.view)
        if (holders[position] == viewHolder) {
            holders.remove(position)
        }
    }

    fun getPageViewAtPosition(position: Int) = holders[position]?.view

    override fun getItemPosition(obj: Any): Int {
        val viewHolder = obj as ViewHolder
        val page = getPageAtPosition(viewHolder.position) ?: return POSITION_NONE
        val old = viewHolder.targets
        if (page.size == old.size && page.indices.all { page[it] === old[it] }) {
            return POSITION_UNCHANGED
        }
        if (page.size != old.size ||
            page.indices.any { getFeatureType(page[it]) !== getFeatureType(old[it]) || page[it].id != old[it].id }
        ) {
            return POSITION_NONE
        }
        viewHolder.targets = page
        onBindViewHolder(viewHolder)
        return POSITION_UNCHANGED
    }

    private fun getPageAtPosition(position: Int): List<SmartspaceTarget>? = pages.getOrNull(position)

    private fun onBindViewHolder(viewHolder: ViewHolder) {
        viewHolder.cards.forEachIndexed { index, card ->
            bindCard(card, viewHolder.targets[index], pages.size > 1)
        }
    }

    /** A card for [target] outside the pager, for the one-card-per-row layout. */
    fun createCard(container: ViewGroup, target: SmartspaceTarget): BcSmartspaceCard = createBaseCard(container, getFeatureType(target)).also { bindCard(it, target, false) }

    /** The card for [target] on a row of its own (see [SmartspaceMediaCard]). */
    fun createMediaCard(container: ViewGroup, target: SmartspaceTarget): SmartspaceMediaCard {
        val card = LayoutInflater.from(container.context)
            .inflate(R.layout.smartspace_card_media, container, false) as SmartspaceMediaCard
        card.setPrimaryTextColor(currentTextColor)
        card.bind(target)
        return card
    }

    private fun bindCard(card: BcSmartspaceCard, target: SmartspaceTarget, multipleCards: Boolean) {
        card.setSmartspaceTarget(target, multipleCards)
        card.setPrimaryTextColor(currentTextColor)
    }

    override fun getCount() = pages.size

    override fun isViewFromObject(view: View, obj: Any): Boolean {
        return view === (obj as ViewHolder).view
    }

    private fun createBaseCard(
        container: ViewGroup,
        featureType: SmartspaceTarget.FeatureType,
    ): BcSmartspaceCard {
        val layout = when (featureType) {
            SmartspaceTarget.FeatureType.FEATURE_WEATHER -> R.layout.smartspace_card_date
            else -> R.layout.smartspace_card
        }
        return LayoutInflater.from(container.context)
            .inflate(layout, container, false) as BcSmartspaceCard
    }

    private fun getFeatureType(target: SmartspaceTarget) = target.featureType

    class ViewHolder internal constructor(
        val position: Int,
        val view: View,
        val cards: List<BcSmartspaceCard>,
        var targets: List<SmartspaceTarget>,
    )
}
