package org.koitharu.kotatsu.extensions.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.util.ext.toLocale
import org.koitharu.kotatsu.core.util.ext.getDisplayName
import org.koitharu.kotatsu.databinding.ActivityInstalledSourcesBinding
import org.koitharu.kotatsu.databinding.ItemExtensionBinding
import org.koitharu.kotatsu.extensions.runtime.ExtensionsRuntime
import org.koitharu.kotatsu.extensions.runtime.TachiyomiMangaSource
import javax.inject.Inject

/**
 * Mango: "Installed", the sources of the installed Mihon / Tachiyomi extensions. Picking one opens it in Mango's
 * usual manga list, where it is browsed, read and downloaded like any other source.
 */
@AndroidEntryPoint
class InstalledSourcesActivity : BaseActivity<ActivityInstalledSourcesBinding>() {

	@Inject
	lateinit var runtime: ExtensionsRuntime

	private val adapter = SourcesAdapter()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityInstalledSourcesBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.external_installed_sources)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.fabBrowse.setOnClickListener {
			startActivity(Intent(this, ExtensionsActivity::class.java))
		}
	}

	override fun onResume() {
		super.onResume()
		load()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val density = resources.displayMetrics.density
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.recyclerView.updatePadding(
			left = bars.left,
			right = bars.right,
			bottom = bars.bottom + (88 * density).toInt(),
		)
		(viewBinding.fabBrowse.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
			it.bottomMargin = bars.bottom + (16 * density).toInt()
			it.marginEnd = bars.right + (16 * density).toInt()
			viewBinding.fabBrowse.layoutParams = it
		}
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun load() {
		viewBinding.progressBar.isVisible = adapter.itemCount == 0
		lifecycleScope.launch {
			val items = withContext(Dispatchers.Default) {
				runCatching { runtime.installed() }.getOrDefault(emptyList()).flatMap { ext ->
					if (ext.error != null) {
						listOf(Item(0L, ext.name, ext.error, ext.pkg, isBroken = true))
					} else {
						ext.sources.map { src ->
							Item(
								id = src.id,
								title = src.name,
								summary = src.lang.takeUnless { it.isEmpty() || it == "all" }
									?.toLocale()?.getDisplayName(this@InstalledSourcesActivity)
									?: getString(R.string.all_languages),
								pkg = ext.pkg,
								isBroken = false,
							)
						}
					}
				}.sortedWith(compareBy({ it.isBroken }, { it.title.lowercase() }))
			}
			adapter.submitList(items)
			viewBinding.progressBar.isVisible = false
			viewBinding.textViewEmpty.isVisible = items.isEmpty()
		}
	}

	private data class Item(
		val id: Long,
		val title: String,
		val summary: String,
		val pkg: String,
		val isBroken: Boolean,
	)

	private inner class SourcesAdapter : ListAdapter<Item, Holder>(Diff) {

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
			Holder(ItemExtensionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

		override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
	}

	private inner class Holder(private val binding: ItemExtensionBinding) : RecyclerView.ViewHolder(binding.root) {

		fun bind(item: Item) {
			binding.textViewTitle.text = item.title
			binding.textViewSummary.text = item.summary
			binding.imageViewIcon.setImageDrawable(runtime.loadIcon(item.pkg))
			binding.progressBar.isVisible = false
			binding.buttonAction.isVisible = false
			binding.root.alpha = if (item.isBroken) 0.5f else 1f
			binding.root.isClickable = !item.isBroken
			binding.root.setBackgroundResource(
				obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
					getResourceId(0, 0).also { recycle() }
				},
			)
			binding.root.setOnClickListener {
				if (!item.isBroken) router.openList(TachiyomiMangaSource(item.id), null, null)
			}
		}
	}

	private object Diff : DiffUtil.ItemCallback<Item>() {
		override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.id == newItem.id && oldItem.pkg == newItem.pkg
		override fun areContentsTheSame(oldItem: Item, newItem: Item) = oldItem == newItem
	}
}
