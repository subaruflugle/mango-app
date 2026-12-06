package org.koitharu.kotatsu.community

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.target
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import org.koitharu.kotatsu.databinding.ItemMangoMessageBinding
import java.text.DateFormat
import java.util.Date

/** Mango: chat bubbles, mine on one side and everyone else's on the other. */
class ChatAdapter(
	private val onLongClick: ((ChatItem) -> Unit)? = null,
	private val onNameClick: ((ChatItem) -> Unit)? = null,
	private val coil: (() -> ImageLoader?)? = null,
) : RecyclerView.Adapter<ChatAdapter.Holder>() {

	data class ChatItem(
		val id: Long,
		val name: String?,
		val badge: String?,
		val text: String,
		val time: Long,
		val isMine: Boolean,
		val username: String? = null,
		val avatarUrl: String? = null,
	)

	val items = ArrayList<ChatItem>()

	private val timeFormat = DateFormat.getTimeInstance(DateFormat.SHORT)

	fun add(newItems: List<ChatItem>) {
		if (newItems.isEmpty()) return
		val start = items.size
		items.addAll(newItems)
		notifyItemRangeInserted(start, newItems.size)
	}

	fun remove(item: ChatItem) {
		val index = items.indexOf(item)
		if (index >= 0) {
			items.removeAt(index)
			notifyItemRemoved(index)
		}
	}

	override fun getItemCount() = items.size

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
		Holder(ItemMangoMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

	override fun onBindViewHolder(holder: Holder, position: Int) {
		val item = items[position]
		val b = holder.binding
		(b.row.layoutParams as LinearLayout.LayoutParams).gravity = if (item.isMine) Gravity.END else Gravity.START
		b.row.requestLayout()
		// the picture sits on the outer edge, next to the bubble
		b.row.removeAllViews()
		if (item.isMine) {
			b.row.addView(b.bubble)
			b.row.addView(b.imageViewAvatar)
		} else {
			b.row.addView(b.imageViewAvatar)
			b.row.addView(b.bubble)
		}
		val loader = coil?.invoke()
		b.imageViewAvatar.isVisible = item.avatarUrl != null && loader != null
		if (item.avatarUrl != null && loader != null) {
			b.imageViewAvatar.shapeAppearanceModel =
				ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
			loader.enqueue(ImageRequest.Builder(b.root.context).data(item.avatarUrl).target(b.imageViewAvatar).build())
		}
		b.imageViewAvatar.setOnClickListener { onNameClick?.invoke(item) }
		val badgeColor = MangoBadgeColors.of(item.badge)
		val normal = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorOnSurface)
		val nameColor = MaterialColors.getColor(b.root, androidx.appcompat.R.attr.colorPrimary)
		b.textViewName.isVisible = !item.name.isNullOrEmpty()
		b.textViewName.text = item.name
		b.textViewName.setTextColor(badgeColor ?: nameColor)
		MangoBadgeColors.setVerified(b.textViewName, item.badge)
		b.textViewName.setOnClickListener { onNameClick?.invoke(item) }
		b.textViewText.text = item.text
		b.textViewText.setTextColor(badgeColor ?: normal)
		b.textViewTime.isVisible = item.time > 0
		b.textViewTime.text = if (item.time > 0) timeFormat.format(Date(item.time)) else null
		b.bubble.setOnLongClickListener {
			onLongClick?.invoke(item)
			onLongClick != null
		}
	}

	class Holder(val binding: ItemMangoMessageBinding) : RecyclerView.ViewHolder(binding.root)
}
