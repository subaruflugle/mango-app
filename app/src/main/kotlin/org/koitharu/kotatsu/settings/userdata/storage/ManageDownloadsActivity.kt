package org.koitharu.kotatsu.settings.userdata.storage

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.View
import android.widget.CheckBox
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.databinding.ActivityManageDownloadsBinding
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import javax.inject.Inject

/** Shows the space taken by downloaded titles and lets the user delete them. */
@AndroidEntryPoint
class ManageDownloadsActivity : BaseActivity<ActivityManageDownloadsBinding>() {

	@Inject
	lateinit var localRepository: LocalMangaRepository

	private class Item(val manga: Manga, val size: Long)

	private val items = ArrayList<Item>()
	private val selected = HashSet<Long>()
	private val adapter = RowsAdapter()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityManageDownloadsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		setTitle(R.string.manage_downloads)
		viewBinding.recyclerView.layoutManager = LinearLayoutManager(this)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.buttonSelectAll.setOnClickListener {
			if (selected.size == items.size) selected.clear() else items.forEach { selected.add(it.manga.id) }
			refreshUi()
		}
		viewBinding.buttonDelete.setOnClickListener { confirmDelete() }
		load()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right)
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	private fun load() = lifecycleScope.launch {
		viewBinding.progressBar.isVisible = true
		val list = withContext(Dispatchers.Default) {
			runCatchingCancellable {
				localRepository.getList(0, null, null).map { Item(it, sizeOf(it)) }.sortedByDescending { it.size }
			}.getOrDefault(emptyList())
		}
		items.clear()
		items.addAll(list)
		selected.retainAll(items.map { it.manga.id }.toSet())
		viewBinding.progressBar.isVisible = false
		refreshUi()
	}

	private fun sizeOf(manga: Manga): Long = runCatching {
		LocalManga(manga).file.let { f -> if (f.isDirectory) f.walkTopDown().filter(File::isFile).sumOf { it.length() } else f.length() }
	}.getOrDefault(0L)

	private fun refreshUi() {
		val total = items.sumOf { it.size }
		viewBinding.textSummary.text = if (items.isEmpty()) {
			getString(R.string.manage_downloads_empty)
		} else {
			getString(R.string.manage_downloads_summary, items.size, FileSize.BYTES.format(this, total))
		}
		val chosen = items.filter { it.manga.id in selected }
		viewBinding.buttonDelete.text = getString(R.string.manage_downloads_delete, chosen.size)
		viewBinding.buttonDelete.isEnabled = chosen.isNotEmpty()
		adapter.notifyDataSetChanged()
	}

	private fun confirmDelete() {
		val chosen = items.filter { it.manga.id in selected }
		if (chosen.isEmpty()) return
		val freed = FileSize.BYTES.format(this, chosen.sumOf { it.size })
		MaterialAlertDialogBuilder(this)
			.setMessage(getString(R.string.manage_downloads_confirm, chosen.size, freed))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.delete) { _, _ ->
				lifecycleScope.launch {
					viewBinding.progressBar.isVisible = true
					withContext(Dispatchers.Default) {
						chosen.forEach { runCatchingCancellable { localRepository.delete(it.manga) } }
					}
					selected.clear()
					load()
				}
			}.show()
	}

	private inner class RowsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

		override fun getItemCount() = items.size

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
			val box = CheckBox(parent.context).apply {
				layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
				val pad = (16 * resources.displayMetrics.density).toInt()
				setPadding(pad, pad / 2, pad, pad / 2)
			}
			return object : RecyclerView.ViewHolder(box) {}
		}

		override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
			val item = items[position]
			val box = holder.itemView as CheckBox
			box.setOnCheckedChangeListener(null)
			box.text = item.manga.title + "\n" + FileSize.BYTES.format(box.context, item.size)
			box.isChecked = item.manga.id in selected
			box.setOnCheckedChangeListener { _, checked ->
				if (checked) selected.add(item.manga.id) else selected.remove(item.manga.id)
				val chosen = items.count { it.manga.id in selected }
				viewBinding.buttonDelete.text = getString(R.string.manage_downloads_delete, chosen)
				viewBinding.buttonDelete.isEnabled = chosen > 0
			}
		}
	}

	companion object {
		fun newIntent(context: Context) = Intent(context, ManageDownloadsActivity::class.java)
	}
}
