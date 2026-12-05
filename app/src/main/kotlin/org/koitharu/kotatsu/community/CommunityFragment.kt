package org.koitharu.kotatsu.community

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.databinding.FragmentMangoCommunityBinding
import org.koitharu.kotatsu.databinding.ItemMangoGroupBinding
import javax.inject.Inject

/** Mango: the community tab, with the assistant on top and everyone's group chats below. */
@AndroidEntryPoint
class CommunityFragment : BaseFragment<FragmentMangoCommunityBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private val adapter = GroupsAdapter()
	private var canCreate = false
	private var limit = 1

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?) =
		FragmentMangoCommunityBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentMangoCommunityBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		binding.recyclerView.adapter = adapter
		applyLayout(LayoutChoice.isGrid(requireContext(), "community"))
		binding.fabLayout.setOnClickListener {
			val grid = !LayoutChoice.isGrid(requireContext(), "community")
			LayoutChoice.set(requireContext(), "community", grid)
			applyLayout(grid)
		}
		binding.swipeRefresh.setOnRefreshListener { load() }
		binding.fabCreate.setOnClickListener { onCreateClick() }
		binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
			override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
				if (dy > 8) binding.fabCreate.shrink() else if (dy < -8) binding.fabCreate.extend()
			}
		})
	}

	override fun onResume() {
		super.onResume()
		load()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val binding = viewBinding ?: return insets
		val base = resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		binding.recyclerView.updatePadding(
			left = bars.left + base,
			right = bars.right + base,
			top = bars.top + base,
			bottom = bars.bottom + base * 10,
		)
		binding.fabLayout.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			bottomMargin = bars.bottom + base * 2
			marginStart = bars.left + base * 2
		}
		binding.fabCreate.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			bottomMargin = bars.bottom + base * 2
			marginEnd = bars.right + base * 2
		}
		return WindowInsetsCompat.CONSUMED
	}

	private fun applyLayout(grid: Boolean) {
		val binding = viewBinding ?: return
		binding.recyclerView.layoutManager = if (grid) {
			androidx.recyclerview.widget.GridLayoutManager(requireContext(), 2)
		} else {
			androidx.recyclerview.widget.LinearLayoutManager(requireContext())
		}
		binding.fabLayout.setImageResource(if (grid) R.drawable.ic_list else R.drawable.ic_grid)
	}

	private fun load() {
		val binding = viewBinding ?: return
		binding.swipeRefresh.isRefreshing = true
		viewLifecycleOwner.lifecycleScope.launch {
			try {
				val list = account.groups()
				canCreate = list.canCreate
				limit = list.limit
				adapter.groups = list.groups
				adapter.unread = runCatching { account.conversations().sumOf { it.unread } }.getOrDefault(0)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				toast(e.message ?: getString(R.string.error_occurred))
			} finally {
				viewBinding?.swipeRefresh?.isRefreshing = false
			}
		}
	}

	private fun onCreateClick() {
		if (!canCreate) {
			MaterialAlertDialogBuilder(requireContext())
				.setTitle(R.string.mango_group_limit_title)
				.setMessage(getString(R.string.mango_group_limit_text, limit))
				.setPositiveButton(R.string.mango_pro) { _, _ ->
					startActivity(Intent(requireContext(), org.koitharu.kotatsu.account.ui.MangoProActivity::class.java))
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
			return
		}
		val ctx = requireContext()
		val pad = resources.getDimensionPixelOffset(R.dimen.screen_padding)
		val nameLayout = TextInputLayout(ctx).apply { hint = getString(R.string.mango_group_name) }
		val nameEdit = TextInputEditText(nameLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			maxLines = 1
		}
		nameLayout.addView(nameEdit)
		val descLayout = TextInputLayout(ctx).apply { hint = getString(R.string.mango_group_description) }
		val descEdit = TextInputEditText(descLayout.context).apply {
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			maxLines = 4
		}
		descLayout.addView(descEdit)
		val box = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad, pad / 2, pad, 0)
			addView(nameLayout)
			addView(descLayout)
		}
		MaterialAlertDialogBuilder(ctx)
			.setTitle(R.string.mango_group_create)
			.setView(box)
			.setPositiveButton(R.string.mango_group_create_action) { _, _ ->
				val name = nameEdit.text?.toString().orEmpty().trim()
				val desc = descEdit.text?.toString().orEmpty().trim()
				viewLifecycleOwner.lifecycleScope.launch {
					try {
						val group = account.createGroup(name, desc)
						openGroup(group)
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						toast(e.message ?: getString(R.string.error_occurred))
					}
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun openGroup(group: MangoAccount.Group) {
		startActivity(GroupChatActivity.intent(requireContext(), group.id, group.name, group.isMine))
	}

	private fun toast(text: String) {
		context?.let { Toast.makeText(it, text, Toast.LENGTH_SHORT).show() }
	}

	private inner class GroupsAdapter : RecyclerView.Adapter<GroupsAdapter.Holder>() {

		var groups: List<MangoAccount.Group> = emptyList()
			set(value) {
				field = value
				@Suppress("NotifyDataSetChanged")
				notifyDataSetChanged()
			}

		var unread = 0
			set(value) {
				if (field != value) {
					field = value
					notifyItemChanged(1)
				}
			}

		override fun getItemCount() = groups.size + HEADERS

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(ItemMangoGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val b = holder.binding
			if (position == 0) {
				b.imageViewIcon.setImageResource(R.drawable.ic_mango_ai)
				b.textViewTitle.setText(R.string.mango_assistant)
				b.textViewSubtitle.setText(R.string.mango_assistant_summary)
				b.textViewMeta.setText(R.string.mango_assistant_meta)
				b.root.setOnClickListener {
					startActivity(Intent(it.context, AssistantActivity::class.java))
				}
				return
			}
			if (position == 1) {
				b.imageViewIcon.setImageResource(R.drawable.ic_mango_message)
				b.textViewTitle.setText(R.string.mango_messages)
				b.textViewSubtitle.setText(R.string.mango_messages_summary)
				b.textViewMeta.text = if (unread > 0) getString(R.string.mango_messages_unread, unread) else null
				b.root.setOnClickListener { startActivity(Intent(it.context, ConversationsActivity::class.java)) }
				return
			}
			if (position == 2) {
				b.imageViewIcon.setImageResource(R.drawable.ic_mango_person)
				b.textViewTitle.text = account.displayName ?: getString(R.string.mango_profile)
				b.textViewSubtitle.setText(R.string.mango_profile_summary)
				b.textViewMeta.text = account.username?.let { "@$it" }
				b.root.setOnClickListener { startActivity(ProfileActivity.intent(it.context, null)) }
				return
			}
			if (position == 3) {
				b.imageViewIcon.setImageResource(R.drawable.ic_star_rate)
				b.textViewTitle.setText(R.string.mango_top_rated)
				b.textViewSubtitle.setText(R.string.mango_top_rated_summary)
				b.textViewMeta.text = null
				b.root.setOnClickListener { startActivity(Intent(it.context, TopRatedActivity::class.java)) }
				return
			}
			val g = groups[position - HEADERS]
			b.imageViewIcon.setImageResource(R.drawable.ic_mango_community)
			b.textViewTitle.text = g.name
			b.textViewSubtitle.text = g.description.ifEmpty { getString(R.string.mango_group_by, g.ownerName) }
			b.textViewMeta.text = buildString {
				append(getString(R.string.mango_group_messages, g.count))
				append(" · ")
				append(getString(R.string.mango_group_by, g.ownerName))
				if (g.isMine) append(" · ").append(getString(R.string.mango_group_yours))
			}
			b.root.setOnClickListener { openGroup(g) }
		}

		inner class Holder(val binding: ItemMangoGroupBinding) : RecyclerView.ViewHolder(binding.root)
	}

	private companion object {
		const val HEADERS = 4
	}
}
