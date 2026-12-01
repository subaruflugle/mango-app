package org.koitharu.kotatsu.community

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.account.MangoAccount
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoListBinding
import org.koitharu.kotatsu.databinding.ItemMangoGroupBinding
import javax.inject.Inject

/** Mango: the private conversations, newest first. */
@AndroidEntryPoint
class ConversationsActivity : BaseActivity<ActivityMangoListBinding>() {

	@Inject
	lateinit var account: MangoAccount

	private val adapter = Adapter()
	private var loadedOnce = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoListBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_messages)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				while (true) {
					load()
					delay(8000)
				}
			}
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val pad = resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left + pad, right = bars.right + pad, bottom = bars.bottom + pad)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private suspend fun load() {
		try {
			adapter.items = account.conversations()
			viewBinding.textViewEmpty.isVisible = adapter.items.isEmpty()
			viewBinding.textViewEmpty.setText(R.string.mango_messages_empty)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			if (!loadedOnce) Toast.makeText(this, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
		} finally {
			loadedOnce = true
			viewBinding.progressBar.isVisible = false
		}
	}

	private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {

		var items: List<MangoAccount.Conversation> = emptyList()
			set(value) {
				field = value
				@Suppress("NotifyDataSetChanged")
				notifyDataSetChanged()
			}

		override fun getItemCount() = items.size

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(ItemMangoGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val c = items[position]
			val b = holder.binding
			b.imageViewIcon.setImageResource(R.drawable.ic_mango_person)
			b.textViewTitle.text = c.shownName
			MangoBadgeColors.setVerified(b.textViewTitle, c.badge)
			b.textViewSubtitle.text = c.lastText
			b.textViewMeta.text = buildString {
				append(DateUtils.getRelativeTimeSpanString(c.last))
				if (c.unread > 0) append(" · ").append(getString(R.string.mango_messages_unread, c.unread))
			}
			b.root.setOnClickListener {
				startActivity(DmChatActivity.intent(it.context, c.username, c.shownName))
			}
		}

		inner class Holder(val binding: ItemMangoGroupBinding) : RecyclerView.ViewHolder(binding.root)
	}
}
