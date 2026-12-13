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
import android.view.Menu
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.ui.widgets.ChipsView.ChipModel
import org.koitharu.kotatsu.core.util.LocaleComparator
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
class InstalledSourcesActivity : BaseActivity<ActivityInstalledSourcesBinding>(), ChipsView.OnChipClickListener {

	@Inject
	lateinit var runtime: ExtensionsRuntime

	@Inject
	lateinit var settings: org.koitharu.kotatsu.core.prefs.AppSettings

	@Inject
	lateinit var health: org.koitharu.kotatsu.extensions.runtime.ExtensionsHealth

	private var isChecking = false

	private val adapter = SourcesAdapter()

	/** Everything installed; the chips pick what is shown. */
	private var allItems: List<Item> = emptyList()
	private var filterLocale: String? = null
	private var filterPkg: String? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityInstalledSourcesBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.external_installed_sources)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.chipsFilter.onChipClickListener = this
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

	private fun load(check: Boolean = true) {
		viewBinding.progressBar.isVisible = adapter.itemCount == 0
		lifecycleScope.launch {
			val extensions = withContext(Dispatchers.Default) {
				runCatching { runtime.installed() }.getOrDefault(emptyList())
			}
			val items = withContext(Dispatchers.Default) {
				extensions.flatMap { ext ->
					if (health.isExtensionBroken(ext)) {
						// does not work: shown greyed out at the end with a button to remove it
						listOf(
							Item(
								0L, ext.name, getString(R.string.external_broken), ext.pkg, ext.name, null,
								isBroken = true,
							),
						)
					} else {
						ext.sources.filterNot { health.isBroken(ext, it.id) }.map { src ->
							Item(
								id = src.id,
								title = src.name,
								summary = src.lang.takeUnless { it.isEmpty() || it == "all" }
									?.toLocale()?.getDisplayName(this@InstalledSourcesActivity)
									?: getString(R.string.all_languages),
								pkg = ext.pkg,
								extName = ext.name,
								lang = src.lang.takeUnless { it.isEmpty() || it == "all" },
								isBroken = false,
							)
						}
					}
				}.sortedWith(compareBy({ it.isBroken }, { it.title.lowercase() }))
			}
			allItems = items
			if (filterPkg != null && items.none { it.pkg == filterPkg }) filterPkg = null
			viewBinding.progressBar.isVisible = false
			applyFilter()
			if (check && !isChecking && extensions.isNotEmpty()) {
				isChecking = true
				val changed = runCatching { health.check(extensions) }.getOrDefault(false)
				isChecking = false
				if (changed) load(check = false)
			}
		}
	}

	private fun uninstall(pkg: String) {
		if (runtime.removeApk(pkg)) {
			load(check = false)
			return
		}
		try {
			startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg")))
		} catch (_: android.content.ActivityNotFoundException) {
		}
	}

	override fun onChipClick(chip: Chip, data: Any?) {
		if (data == CHIP_EXTENSION) showExtensionsMenu(chip) else showLocalesMenu(chip)
	}

	private fun applyFilter() {
		val shown = allItems.filter { item ->
			(filterPkg == null || item.pkg == filterPkg) &&
				(filterLocale == null || item.lang == null || item.lang == filterLocale)
		}
		adapter.submitList(shown)
		viewBinding.textViewEmpty.isVisible = shown.isEmpty()
		viewBinding.scrollViewChips.isVisible = allItems.isNotEmpty()
		val extName = allItems.firstOrNull { it.pkg == filterPkg }?.extName
		viewBinding.chipsFilter.setChips(
			listOf(
				// like Usagi: which install the sources come from
				ChipModel(
					title = extName ?: getString(R.string.external_all_extensions),
					icon = R.drawable.ic_manga_source,
					isDropdown = true,
					data = CHIP_EXTENSION,
				),
				ChipModel(
					title = filterLocale?.toLocale().getDisplayName(this),
					icon = R.drawable.ic_language,
					isDropdown = true,
				),
			),
		)
	}

	private fun showExtensionsMenu(anchor: View) {
		val extensions = allItems.distinctBy { it.pkg }.sortedBy { it.extName.lowercase() }
		val menu = PopupMenu(this, anchor)
		menu.menu.add(Menu.NONE, Menu.NONE, 0, R.string.external_all_extensions)
		extensions.forEachIndexed { i, item -> menu.menu.add(Menu.NONE, Menu.NONE, i + 1, item.extName) }
		menu.setOnMenuItemClickListener {
			filterPkg = extensions.getOrNull(it.order - 1)?.pkg
			applyFilter()
			true
		}
		menu.show()
	}

	private fun showLocalesMenu(anchor: View) {
		val locales = ArrayList<Pair<String?, java.util.Locale?>>()
		locales += null to null
		allItems.mapNotNullTo(HashSet()) { it.lang }.mapTo(locales) { it to it.toLocale() }
		locales.sortWith(compareBy(nullsFirst(LocaleComparator())) { it.second })
		val menu = PopupMenu(this, anchor)
		for ((i, lc) in locales.withIndex()) {
			menu.menu.add(Menu.NONE, Menu.NONE, i, lc.second.getDisplayName(this))
		}
		menu.setOnMenuItemClickListener {
			filterLocale = locales.getOrNull(it.order)?.first
			applyFilter()
			true
		}
		menu.show()
	}

	/** Koma: the menu of one installed source: hidden mode and its settings. */
	private fun showSourceMenu(anchor: View, item: Item) {
		if (item.isBroken) return
		val source = TachiyomiMangaSource(item.id)
		val menu = PopupMenu(this, anchor)
		menu.menu.add(Menu.NONE, 1, 0, R.string.koma_hidden_mode).apply {
			isCheckable = true
			isChecked = settings.isSourceHidden(source.name)
		}
		menu.menu.add(Menu.NONE, 2, 1, R.string.settings)
		menu.setOnMenuItemClickListener {
			when (it.itemId) {
				1 -> {
					val on = !settings.isSourceHidden(source.name)
					settings.setSourcesHidden(listOf(source.name), on)
					android.widget.Toast.makeText(
						this,
						if (on) R.string.koma_hidden_enabled else R.string.koma_hidden_disabled,
						android.widget.Toast.LENGTH_SHORT,
					).show()
					adapter.notifyDataSetChanged()
				}

				2 -> router.openSourceSettings(source)
			}
			true
		}
		menu.show()
	}

	private data class Item(
		val id: Long,
		val title: String,
		val summary: String,
		val pkg: String,
		val extName: String,
		val lang: String?,
		val isBroken: Boolean,
	)

	private companion object {
		const val CHIP_EXTENSION = "extension"
	}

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
			binding.buttonAction.isVisible = item.isBroken
			binding.buttonAction.setText(R.string.delete)
			binding.buttonAction.setOnClickListener { uninstall(item.pkg) }
			binding.textViewTitle.alpha = if (item.isBroken) 0.5f else 1f
			binding.textViewSummary.alpha = if (item.isBroken) 0.5f else 1f
			binding.root.isClickable = !item.isBroken
			binding.root.setBackgroundResource(
				obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
					getResourceId(0, 0).also { recycle() }
				},
			)
			val hidden = !item.isBroken && settings.isSourceHidden(TachiyomiMangaSource(item.id).name)
			binding.textViewSummary.text = if (hidden) {
				item.summary + " · " + getString(R.string.koma_hidden_mode)
			} else {
				item.summary
			}
			binding.buttonMore.isVisible = !item.isBroken
			binding.buttonMore.setOnClickListener { showSourceMenu(it, item) }
			binding.root.setOnLongClickListener {
				showSourceMenu(binding.buttonMore, item)
				true
			}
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
