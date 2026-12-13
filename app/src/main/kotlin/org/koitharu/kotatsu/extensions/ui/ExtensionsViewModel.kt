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
	private val health: org.koitharu.kotatsu.extensions.runtime.ExtensionsHealth,
	private val runtime: org.koitharu.kotatsu.extensions.runtime.ExtensionsRuntime,
) : ViewModel() {

	sealed interface Row {
		data class Header(val repo: ExtensionRepo) : Row
		data class Item(val ext: RemoteExtension, val installed: Long?, val isDownloading: Boolean) : Row
	}

	sealed interface Event {
		data class Error(val error: Throwable) : Event
		data class RepoAdded(val name: String, val count: Int) : Event
	}

	private val _rows = MutableStateFlow<List<Row>>(emptyList())
	val rows = _rows.asStateFlow()

	private val _isLoading = MutableStateFlow(false)
	val isLoading = _isLoading.asStateFlow()

	private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 4)
	val events = _events.asSharedFlow()

	/** What the chips show: the chosen language, the languages there are, and the checked filters. */
	data class Filter(
		val locale: String?,
		val locales: List<String>,
		val installedOnly: Boolean,
		val updatesOnly: Boolean,
	)

	private val _filter = MutableStateFlow(Filter(null, emptyList(), installedOnly = false, updatesOnly = false))
	val filter = _filter.asStateFlow()
	private var isLocaleChosen = false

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

	fun setLocale(value: String?) {
		isLocaleChosen = true
		_filter.value = _filter.value.copy(locale = value)
		refreshInstalled()
	}

	fun setInstalledOnly(value: Boolean) {
		_filter.value = _filter.value.copy(installedOnly = value, updatesOnly = if (value) false else _filter.value.updatesOnly)
		refreshInstalled()
	}

	fun setUpdatesOnly(value: Boolean) {
		_filter.value = _filter.value.copy(updatesOnly = value, installedOnly = if (value) false else _filter.value.installedOnly)
		refreshInstalled()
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

	/** Removes an extension kept inside the app. False when it is an app installed on the phone. */
	fun removePrivate(pkg: String): Boolean {
		val removed = runtime.removeApk(pkg)
		if (removed) refreshInstalled()
		return removed
	}

	fun install(ext: RemoteExtension) {
		if (!downloading.add(ext.pkg)) return
		viewModelScope.launch(Dispatchers.Default) {
			publish()
			try {
				runtime.installApk(repository.downloadApk(ext))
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
		updateLocales()
		val f = _filter.value
		val q = query.lowercase(Locale.ROOT)
		val result = ArrayList<Row>()
		for (repo in repos) {
			val items = repo.extensions
				.filter { q.isEmpty() || q in it.name.lowercase(Locale.ROOT) }
				.filter { f.locale == null || f.locale in it.languages || LANG_ALL in it.languages }
				.map { Row.Item(it, repository.installedVersion(it.pkg), it.pkg in downloading) }
				// versions found broken are not offered again, unless installed (to remove them) or updated
				.filter { it.installed != null || !health.isBrokenVersion(it.ext.pkg, it.ext.versionCode) }
				.filter { !f.installedOnly || it.installed != null }
				.filter { !f.updatesOnly || (it.installed != null && it.installed < it.ext.versionCode) }
			val isFiltered = q.isNotEmpty() || f.locale != null || f.installedOnly || f.updatesOnly
			if (isFiltered && items.isEmpty()) continue
			result += Row.Header(repo)
			// Installed and updatable first, then the rest by name
			items.sortedBy { if (it.installed == null) 1 else 0 }.forEach { result += it }
		}
		_rows.value = result
	}

	/** Languages found in the repositories; the first time, the app's own language is picked if there is one. */
	private fun updateLocales() {
		val all = repos.flatMapTo(HashSet()) { r -> r.extensions.flatMap { it.languages } }
		all.remove(LANG_ALL)
		all.remove("")
		val locales = all.sorted()
		var locale = _filter.value.locale
		if (!isLocaleChosen && locale == null && locales.isNotEmpty()) {
			val own = Locale.getDefault().language
			if (own in locales) locale = own
		}
		_filter.value = _filter.value.copy(locales = locales, locale = locale)
	}

	private companion object {
		const val LANG_ALL = "all"
	}
}
