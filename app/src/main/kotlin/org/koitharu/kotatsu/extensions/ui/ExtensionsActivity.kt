package org.koitharu.kotatsu.extensions.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.MenuProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.ImageLoader
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.chip.Chip
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.ui.widgets.ChipsView.ChipModel
import org.koitharu.kotatsu.core.util.LocaleComparator
import org.koitharu.kotatsu.core.util.ext.getDisplayName
import org.koitharu.kotatsu.core.util.ext.toLocale
import org.koitharu.kotatsu.databinding.ActivityExtensionsBinding
import org.koitharu.kotatsu.extensions.data.ExtensionRepo
import org.koitharu.kotatsu.extensions.data.RemoteExtension
import java.io.File
import javax.inject.Inject

/** Mango: external sources, Mihon/Tachiyomi extensions installed from extension repositories. */
@AndroidEntryPoint
class ExtensionsActivity : BaseActivity<ActivityExtensionsBinding>(), ChipsView.OnChipClickListener {

	@Inject
	lateinit var coil: ImageLoader

	private val viewModel by viewModels<ExtensionsViewModel>()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityExtensionsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		val adapter = ExtensionsAdapter(coil, viewModel::install, ::uninstall, ::confirmRemoveRepo)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.fabAdd.setOnClickListener { showAddRepoDialog() }
		addMenuProvider(SearchMenu())
		viewBinding.chipsFilter.onChipClickListener = this
		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.STARTED) {
				launch {
					viewModel.rows.collect {
						adapter.submitList(it)
						viewBinding.textViewEmpty.isVisible = it.isEmpty() && !viewModel.isLoading.value
					}
				}
				launch {
					viewModel.isLoading.collect {
						viewBinding.progressBar.isVisible = it
						viewBinding.textViewEmpty.isVisible = !it && viewModel.rows.value.isEmpty()
					}
				}
				launch { viewModel.events.collect(::onEvent) }
				launch { viewModel.filter.collect(::updateChips) }
			}
		}
	}

	override fun onResume() {
		super.onResume()
		viewModel.refreshInstalled()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom + 88.dp)
		(viewBinding.fabAdd.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let {
			it.bottomMargin = bars.bottom + 16.dp
			it.marginEnd = bars.right + 16.dp
			viewBinding.fabAdd.layoutParams = it
		}
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), androidx.core.graphics.Insets.NONE)
			.build()
	}

	private val Int.dp: Int
		get() = (this * resources.displayMetrics.density).toInt()

	override fun onChipClick(chip: Chip, data: Any?) {
		when (data) {
			CHIP_INSTALLED -> viewModel.setInstalledOnly(!chip.isChecked)
			CHIP_UPDATES -> viewModel.setUpdatesOnly(!chip.isChecked)
			else -> showLocalesMenu(chip)
		}
	}

	/** Same chips as the sources catalog: the language first, then what to show. */
	private fun updateChips(filter: ExtensionsViewModel.Filter) {
		viewBinding.chipsFilter.setChips(
			listOf(
				ChipModel(
					title = filter.locale?.toLocale().getDisplayName(this),
					icon = R.drawable.ic_language,
					isDropdown = true,
				),
				ChipModel(
					title = getString(R.string.external_installed),
					isChecked = filter.installedOnly,
					data = CHIP_INSTALLED,
				),
				ChipModel(
					title = getString(R.string.external_updates),
					icon = R.drawable.ic_updated,
					isChecked = filter.updatesOnly,
					data = CHIP_UPDATES,
				),
			),
		)
	}

	private fun showLocalesMenu(anchor: View) {
		val locales = ArrayList<Pair<String?, java.util.Locale?>>()
		locales += null to null
		viewModel.filter.value.locales.mapTo(locales) { it to it.toLocale() }
		locales.sortWith(compareBy(nullsFirst(LocaleComparator())) { it.second })
		val menu = PopupMenu(this, anchor)
		for ((i, lc) in locales.withIndex()) {
			menu.menu.add(Menu.NONE, Menu.NONE, i, lc.second.getDisplayName(this))
		}
		menu.setOnMenuItemClickListener {
			viewModel.setLocale(locales.getOrNull(it.order)?.first)
			true
		}
		menu.show()
	}

	private fun onEvent(event: ExtensionsViewModel.Event) {
		when (event) {
			is ExtensionsViewModel.Event.Install -> startInstall(event.apk)
			is ExtensionsViewModel.Event.Error -> Toast.makeText(
				this,
				event.error.message ?: getString(R.string.error_occurred),
				Toast.LENGTH_LONG,
			).show()

			is ExtensionsViewModel.Event.RepoAdded -> Toast.makeText(
				this,
				getString(R.string.external_repo_added, event.name, event.count),
				Toast.LENGTH_LONG,
			).show()
		}
	}

	private fun startInstall(apk: File) {
		// Android asks once to allow Mango to install apps
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
			Toast.makeText(this, R.string.external_allow_install, Toast.LENGTH_LONG).show()
			try {
				startActivity(
					Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri()),
				)
			} catch (_: ActivityNotFoundException) {
			}
			return
		}
		val uri = FileProvider.getUriForFile(this, "$packageName.files", apk)
		val intent = Intent(Intent.ACTION_VIEW)
			.setDataAndType(uri, "application/vnd.android.package-archive")
			.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
		try {
			startActivity(intent)
		} catch (e: ActivityNotFoundException) {
			Toast.makeText(this, R.string.error_occurred, Toast.LENGTH_SHORT).show()
		}
	}

	private fun uninstall(ext: RemoteExtension) {
		MaterialAlertDialogBuilder(this)
			.setTitle(ext.name)
			.setMessage(R.string.external_uninstall_confirm)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.delete) { _, _ ->
				try {
					startActivity(Intent(Intent.ACTION_DELETE, "package:${ext.pkg}".toUri()))
				} catch (_: ActivityNotFoundException) {
				}
			}.show()
	}

	private fun confirmRemoveRepo(repo: ExtensionRepo) {
		MaterialAlertDialogBuilder(this)
			.setTitle(repo.name)
			.setMessage(R.string.external_remove_repo_confirm)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.remove) { _, _ -> viewModel.removeRepo(repo.url) }
			.show()
	}

	private fun showAddRepoDialog() {
		val input = EditText(this).apply {
			hint = "https://…/index.pb"
			isSingleLine = true
			inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
		}
		val container = FrameLayout(this).apply {
			val pad = 20.dp
			setPadding(pad, 8.dp, pad, 0)
			addView(input)
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.external_add_repo)
			.setMessage(R.string.external_add_repo_summary)
			.setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.add) { _, _ ->
				val url = input.text.toString().trim()
				if (url.isNotEmpty()) viewModel.addRepo(url)
			}.show()
	}

	private companion object {
		const val CHIP_INSTALLED = "installed"
		const val CHIP_UPDATES = "updates"
	}

	private inner class SearchMenu : MenuProvider, SearchView.OnQueryTextListener {

		override fun onCreateMenu(menu: Menu, menuInflater: android.view.MenuInflater) {
			val item = menu.add(Menu.NONE, R.id.action_search, Menu.NONE, R.string.search)
			val attrs = obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.actionModeWebSearchDrawable))
			item.icon = attrs.getDrawable(0)
			attrs.recycle()
			item.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
			item.actionView = SearchView(this@ExtensionsActivity).also { it.setOnQueryTextListener(this) }
			menu.add(Menu.NONE, View.generateViewId(), Menu.NONE, R.string.update).setOnMenuItemClickListener {
				viewModel.reload()
				true
			}
		}

		override fun onMenuItemSelected(menuItem: MenuItem) = false

		override fun onQueryTextSubmit(query: String?) = true

		override fun onQueryTextChange(newText: String?): Boolean {
			viewModel.setQuery(newText.orEmpty())
			return true
		}
	}
}
