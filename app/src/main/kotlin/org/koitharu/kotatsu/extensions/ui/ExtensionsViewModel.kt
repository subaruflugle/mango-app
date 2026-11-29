package org.koitharu.kotatsu.extensions.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.extensions.data.ExtensionRepo
import org.koitharu.kotatsu.extensions.data.ExtensionsRepository
import org.koitharu.kotatsu.extensions.data.RemoteExtension
import java.io.File
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ExtensionsViewModel @Inject constructor(
	private val repository: ExtensionsRepository,
) : ViewModel() {

	sealed interface Row {
		data class Header(val repo: ExtensionRepo) : Row
		data class Item(val ext: RemoteExtension, val installed: Long?, val isDownloading: Boolean) : Row
	}

	sealed interface Event {
		data class Install(val apk: File) : Event
		data class Error(val error: Throwable) : Event
		data class RepoAdded(val name: String, val count: Int) : Event
	}

	private val _rows = MutableStateFlow<List<Row>>(emptyList())
	val rows = _rows.asStateFlow()

	private val _isLoading = MutableStateFlow(false)
	val isLoading = _isLoading.asStateFlow()

	private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 4)
	val events = _events.asSharedFlow()

	private var repos: List<ExtensionRepo> = emptyList()
	private var query: String = ""
	private val downloading = HashSet<String>()

	init {
		reload()
	}

	fun reload() {
		viewModelScope.launch(Dispatchers.Default) {
			_isLoading.value = true
			repos = repository.loadAll()
			_isLoading.value = false
			publish()
		}
	}

	/** Installed state changes outside the app (installer, uninstall), so it is read again on every return. */
	fun refreshInstalled() {
		viewModelScope.launch(Dispatchers.Default) { publish() }
	}

	fun setQuery(value: String) {
		query = value.trim()
		refreshInstalled()
	}

	fun addRepo(url: String) {
		viewModelScope.launch(Dispatchers.Default) {
			_isLoading.value = true
			try {
				val repo = repository.addRepo(url)
				_events.emit(Event.RepoAdded(repo.name, repo.extensions.size))
				repos = repository.loadAll()
				publish()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				_events.emit(Event.Error(e))
			} finally {
				_isLoading.value = false
			}
		}
	}

	fun removeRepo(url: String) {
		repository.removeRepo(url)
		repos = repos.filterNot { it.url == url }
		refreshInstalled()
	}

	fun install(ext: RemoteExtension) {
		if (!downloading.add(ext.pkg)) return
		viewModelScope.launch(Dispatchers.Default) {
			publish()
			try {
				_events.emit(Event.Install(repository.downloadApk(ext)))
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				_events.emit(Event.Error(e))
			} finally {
				downloading.remove(ext.pkg)
				publish()
			}
		}
	}

	private fun publish() {
		val q = query.lowercase(Locale.ROOT)
		val result = ArrayList<Row>()
		for (repo in repos) {
			val items = repo.extensions.filter { q.isEmpty() || q in it.name.lowercase(Locale.ROOT) }
			if (q.isNotEmpty() && items.isEmpty()) continue
			result += Row.Header(repo)
			// Installed and updatable first, then the rest by name
			items.map { Row.Item(it, repository.installedVersion(it.pkg), it.pkg in downloading) }
				.sortedBy { if (it.installed == null) 1 else 0 }
				.forEach { result += it }
		}
		_rows.value = result
	}
}
