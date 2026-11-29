package org.koitharu.kotatsu.extensions.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.target
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getDisplayName
import org.koitharu.kotatsu.core.util.ext.toLocale
import org.koitharu.kotatsu.databinding.ItemExtensionBinding
import org.koitharu.kotatsu.databinding.ItemExtensionRepoBinding
import org.koitharu.kotatsu.extensions.data.ExtensionRepo
import org.koitharu.kotatsu.extensions.data.RemoteExtension
import org.koitharu.kotatsu.extensions.ui.ExtensionsViewModel.Row

class ExtensionsAdapter(
	private val coil: ImageLoader,
	private val onInstall: (RemoteExtension) -> Unit,
	private val onUninstall: (RemoteExtension) -> Unit,
	private val onRepoLongClick: (ExtensionRepo) -> Unit,
) : ListAdapter<Row, RecyclerView.ViewHolder>(Diff) {

	override fun getItemViewType(position: Int) = if (getItem(position) is Row.Header) TYPE_HEADER else TYPE_ITEM

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
		val inflater = LayoutInflater.from(parent.context)
		return if (viewType == TYPE_HEADER) {
			HeaderHolder(ItemExtensionRepoBinding.inflate(inflater, parent, false))
		} else {
			ItemHolder(ItemExtensionBinding.inflate(inflater, parent, false))
		}
	}

	override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
		when (val row = getItem(position)) {
			is Row.Header -> (holder as HeaderHolder).bind(row.repo)
			is Row.Item -> (holder as ItemHolder).bind(row)
		}
	}

	private inner class HeaderHolder(private val b: ItemExtensionRepoBinding) : RecyclerView.ViewHolder(b.root) {
		fun bind(repo: ExtensionRepo) {
			b.textViewTitle.text = repo.name
			val ctx = b.root.context
			b.textViewSummary.text = if (repo.error != null) {
				ctx.getString(R.string.external_repo_error, repo.error.message ?: repo.error.javaClass.simpleName)
			} else {
				ctx.resources.getQuantityString(R.plurals.external_extensions_count, repo.extensions.size, repo.extensions.size)
			}
			b.root.setOnLongClickListener {
				onRepoLongClick(repo)
				true
			}
		}
	}

	private inner class ItemHolder(private val b: ItemExtensionBinding) : RecyclerView.ViewHolder(b.root) {
		fun bind(row: Row.Item) {
			val ext = row.ext
			val ctx = b.root.context
			b.textViewTitle.text = ext.name
			val langs = ext.languages.filter { it != "all" }
			val lang = when {
				langs.isEmpty() || langs.size > 3 -> ctx.getString(R.string.various_languages)
				else -> langs.joinToString { it.toLocale().getDisplayName(ctx) }
			}
			b.textViewSummary.text = "${ext.versionName} · $lang"
			coil.enqueue(
				ImageRequest.Builder(ctx)
					.data(ext.iconUrl)
					.target(b.imageViewIcon)
					.build(),
			)
			val installed = row.installed
			b.progressBar.isVisible = row.isDownloading
			b.buttonAction.isVisible = !row.isDownloading
			b.buttonAction.isEnabled = true
			when {
				installed == null -> {
					b.buttonAction.setText(R.string.external_install)
					b.buttonAction.setOnClickListener { onInstall(ext) }
				}

				installed < ext.versionCode -> {
					b.buttonAction.setText(R.string.update)
					b.buttonAction.setOnClickListener { onInstall(ext) }
				}

				else -> {
					b.buttonAction.setText(R.string.external_installed)
					b.buttonAction.setOnClickListener { onUninstall(ext) }
				}
			}
		}
	}

	private object Diff : DiffUtil.ItemCallback<Row>() {
		override fun areItemsTheSame(oldItem: Row, newItem: Row) = when {
			oldItem is Row.Header && newItem is Row.Header -> oldItem.repo.url == newItem.repo.url
			oldItem is Row.Item && newItem is Row.Item -> oldItem.ext.pkg == newItem.ext.pkg
			else -> false
		}

		override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
	}

	private companion object {
		const val TYPE_HEADER = 0
		const val TYPE_ITEM = 1
	}
}
