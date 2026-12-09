// SPDX-License-Identifier: Apache-2.0

package io.github.miner7222.documenteditor

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

// The page cards in page order, followed by the "Add pages" card while more pages fit.
internal class PageAdapter(
    private val pages: MutableList<Page>,
    private val listener: Listener,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    interface Listener {
        fun onPageClick(card: View, page: Page)
        fun onAddPages()
        fun onPageMove(from: Int, to: Int)
    }

    // False until the pages are known, so that nothing is shown before.
    var loaded = false
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    private var recycler: RecyclerView? = null
    private val showsAdd get() = loaded && pages.size < MAX_PAGES

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recycler = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recycler = null
    }

    override fun getItemCount() = if (loaded) pages.size + (if (showsAdd) 1 else 0) else 0

    override fun getItemViewType(position: Int) = if (position < pages.size) TYPE_PAGE else TYPE_ADD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        if (viewType == TYPE_ADD) {
            val view = inflater.inflate(R.layout.add_card, parent, false)
            view.setOnClickListener { listener.onAddPages() }
            return AddHolder(view)
        }
        return PageHolder(inflater.inflate(R.layout.page_card, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is PageHolder) return
        val page = pages[position]
        holder.page = page
        holder.setNumber(position + 1)
        holder.thumbnail.setPageRotation(page.rotation, animate = false)
        val longEdge = thumbnailLongEdge()
        val uri = page.uri
        val cached = Thumbnails.cached(uri, longEdge)
        holder.thumbnail.setBitmap(cached)
        if (cached == null) {
            val resolver = holder.itemView.context.applicationContext.contentResolver
            Thumbnails.load(resolver, uri, longEdge) { bitmap ->
                if (holder.page?.uri == uri) holder.thumbnail.setBitmap(bitmap)
            }
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (holder is PageHolder && payloads.isNotEmpty() && payloads.all { it === NUMBER }) {
            holder.setNumber(position + 1)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is PageHolder) {
            holder.page = null
            holder.thumbnail.setBitmap(null)
            holder.setLifted(false, animate = false)
        }
    }

    fun removeAt(index: Int): Page {
        val hadAdd = showsAdd
        val page = pages.removeAt(index)
        notifyItemRemoved(index)
        if (!hadAdd && showsAdd) notifyItemInserted(pages.size)
        notifyItemRangeChanged(index, pages.size - index, NUMBER)
        return page
    }

    fun insert(index: Int, page: Page) {
        val hadAdd = showsAdd
        pages.add(index, page)
        notifyItemInserted(index)
        if (hadAdd && !showsAdd) notifyItemRemoved(pages.size)
        notifyItemRangeChanged(index + 1, pages.size - index - 1, NUMBER)
    }

    fun move(from: Int, to: Int) {
        pages.add(to, pages.removeAt(from))
        notifyItemMoved(from, to)
    }

    // Rebinds the numbers of all pages, including cards that are cached off screen.
    fun renumber() = notifyItemRangeChanged(0, pages.size, NUMBER)

    // The long edge of a thumbnail cell in pixels. A card is not measured when it is bound, so
    // this comes from the grid.
    private fun thumbnailLongEdge(): Int {
        val list = recycler ?: return FALLBACK_LONG_EDGE
        val spans = (list.layoutManager as? GridLayoutManager)?.spanCount ?: 1
        val width = (list.width - list.paddingLeft - list.paddingRight) / spans
        return if (width > 0) Math.round(width * THUMBNAIL_ASPECT) else FALLBACK_LONG_EDGE
    }

    inner class PageHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: PageThumbnailView = view.findViewById(R.id.page_thumbnail)
        private val number: TextView = view.findViewById(R.id.page_number)
        var page: Page? = null
        private val scaleX = liftSpring(DynamicAnimation.SCALE_X)
        private val scaleY = liftSpring(DynamicAnimation.SCALE_Y)

        init {
            view.setOnClickListener { card -> page?.let { listener.onPageClick(card, it) } }
            // Dragging needs a pointer, so the same move is offered as accessibility actions.
            ViewCompat.setAccessibilityDelegate(view, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    val position = bindingAdapterPosition
                    if (position == RecyclerView.NO_POSITION) return
                    if (position > 0) {
                        info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            R.id.action_move_up, host.context.getString(R.string.move_up)))
                    }
                    if (position < pages.size - 1) {
                        info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            R.id.action_move_down, host.context.getString(R.string.move_down)))
                    }
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    val position = bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) {
                        if (action == R.id.action_move_up && position > 0) {
                            listener.onPageMove(position, position - 1)
                            return true
                        }
                        if (action == R.id.action_move_down && position < pages.size - 1) {
                            listener.onPageMove(position, position + 1)
                            return true
                        }
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            })
        }

        fun setNumber(value: Int) {
            number.text = String.format(itemView.resources.configuration.locales[0], "%d", value)
            itemView.contentDescription = itemView.context.getString(R.string.page_number, value)
        }

        // A dragged card is tinted and slightly larger than the cards it passes over.
        fun setLifted(lifted: Boolean, animate: Boolean) {
            itemView.isActivated = lifted
            val scale = if (lifted) LIFTED_SCALE else 1f
            if (animate) {
                scaleX.animateToFinalPosition(scale)
                scaleY.animateToFinalPosition(scale)
            } else {
                scaleX.cancel()
                scaleY.cancel()
                itemView.scaleX = scale
                itemView.scaleY = scale
            }
        }

        private fun liftSpring(property: DynamicAnimation.ViewProperty) =
            SpringAnimation(itemView, property).apply {
                spring = SpringForce().setStiffness(LIFT_STIFFNESS).setDampingRatio(LIFT_DAMPING)
            }
    }

    class AddHolder(view: View) : RecyclerView.ViewHolder(view)

    companion object {
        const val MAX_PAGES = 20
        const val TYPE_PAGE = 0
        const val TYPE_ADD = 1

        private val NUMBER = Any()
        private const val THUMBNAIL_ASPECT = 1.4142f
        private const val FALLBACK_LONG_EDGE = 512
        private const val LIFTED_SCALE = 1.05f

        // Fast spatial spring of the expressive motion scheme, for small elements.
        private const val LIFT_STIFFNESS = 800f
        private const val LIFT_DAMPING = 0.6f
    }
}
