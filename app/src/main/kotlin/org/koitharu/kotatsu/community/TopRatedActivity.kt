package org.koitharu.kotatsu.community

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.target
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityMangoListBinding
import org.koitharu.kotatsu.databinding.ItemMangoTopWorkBinding
import org.koitharu.kotatsu.sourcescore.data.MangoCommunityBackend
import java.util.Locale
import javax.inject.Inject

/** Mango: the works readers rated highest. Tapping one searches for it. */
@AndroidEntryPoint
class TopRatedActivity : BaseActivity<ActivityMangoListBinding>() {

	@Inject
	lateinit var backend: MangoCommunityBackend

	@Inject
	lateinit var coil: ImageLoader

	private val adapter = Adapter()
	private var sort = "score"

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangoListBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.mango_top_rated)
		viewBinding.recyclerView.adapter = adapter
		load()
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menu.add(0, MENU_SORT, 0, R.string.mango_top_rated_sort)
			.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		if (item.itemId == MENU_SORT) {
			sort = if (sort == "score") "count" else "score"
			load()
			return true
		}
		return super.onOptionsItemSelected(item)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val pad = resources.getDimensionPixelOffset(R.dimen.list_spacing_normal)
		viewBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left + pad, right = bars.right + pad, bottom = bars.bottom + pad)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private fun load() {
		viewBinding.progressBar.isVisible = true
		lifecycleScope.launch {
			try {
				adapter.items = backend.top(sort)
				viewBinding.textViewEmpty.isVisible = adapter.items.isEmpty()
				viewBinding.textViewEmpty.setText(R.string.mango_top_rated_empty)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Toast.makeText(this@TopRatedActivity, e.message ?: getString(R.string.error_occurred), Toast.LENGTH_SHORT).show()
			} finally {
				viewBinding.progressBar.isVisible = false
			}
		}
	}

	private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {

		var items: List<MangoCommunityBackend.TopWork> = emptyList()
			set(value) {
				field = value
				@Suppress("NotifyDataSetChanged")
				notifyDataSetChanged()
			}

		override fun getItemCount() = items.size

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(ItemMangoTopWorkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val w = items[position]
			val b = holder.binding
			b.imageViewCover.setImageResource(R.drawable.ic_star_rate)
			w.cover?.let { url ->
				coil.enqueue(ImageRequest.Builder(b.root.context).data(url).target(b.imageViewCover).build())
			}
			b.textViewTitle.text = "${position + 1}. ${w.title}"
			b.textViewSubtitle.text = String.format(Locale.getDefault(), "★ %.1f", w.average)
			b.textViewMeta.text = getString(R.string.mango_top_rated_votes, w.count)
			b.root.setOnClickListener { router.openSearch(w.title) }
		}

		inner class Holder(val binding: ItemMangoTopWorkBinding) : RecyclerView.ViewHolder(binding.root)
	}

	private companion object {
		const val MENU_SORT = 7201
	}
}
