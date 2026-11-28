package org.koitharu.kotatsu.core.parser.bundle

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.exceptions.CloudFlareException
import org.koitharu.kotatsu.core.exceptions.InteractiveActionRequiredException
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.parsers.exception.AuthRequiredException
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mango: finds the sources that no longer work and takes them away, by itself.
 *
 * Once a day it first installs newer parsers if there are any, then opens the first page of every enabled source.
 * A source that still fails is turned off and hidden like a broken one. When newer parsers arrive later, the sources
 * taken away are given back and tried again, since the update may have repaired them.
 *
 * A failure that is not the source's fault (no internet, a captcha, a login, too many requests) never takes a source
 * away, and neither does a run where nearly everything fails, which means the connection is the problem.
 */
@Singleton
class SourcesHealthCheck @Inject constructor(
	@ApplicationContext context: Context,
	private val settings: AppSettings,
	private val sourcesRepository: Lazy<MangaSourcesRepository>,
	private val repositoryFactory: Lazy<MangaRepository.Factory>,
	private val parsersUpdater: Lazy<ParsersUpdater>,
	private val networkState: Lazy<NetworkState>,
) {

	private val state: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	init {
		deadNames = state.getStringSet(KEY_DEAD, null).orEmpty().toSet()
	}

	fun start() {
		if (!settings.isParsersAutoUpdateEnabled) {
			return
		}
		processLifecycleScope.launch(Dispatchers.IO) {
			try {
				run()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				Log.w(TAG, "Sources health check failed", e)
			}
		}
	}

	private suspend fun run() {
		val isDue = System.currentTimeMillis() - state.getLong(KEY_LAST_CHECK, 0L) >= CHECK_INTERVAL_MS
		if (isDue && !networkState.get().isOfflineOrRestricted()) {
			// Install newer parsers first: they may repair sources that would otherwise be taken away
			runCatching { parsersUpdater.get().checkNow() }
		}
		val bundleVersion = ActiveParsers.bundle.version
		val isNewBundle = bundleVersion != state.getLong(KEY_BUNDLE_VERSION, Long.MIN_VALUE)
		if (isNewBundle && deadNames.isNotEmpty()) {
			// Newer parsers: give back what was taken away, it is tried again below
			val revived = deadNames.mapNotNull { ActiveParsers.findSource(it) }
			sourcesRepository.get().setSourcesEnabled(revived, true)
			saveDead(emptySet())
		}
		if (!isNewBundle && !isDue) {
			return
		}
		if (networkState.get().isOfflineOrRestricted()) {
			return
		}
		val sources = sourcesRepository.get().getEnabledSources()
			.map { it.unwrap() }
			.filterIsInstance<ParserMangaSource>()
		if (sources.isEmpty()) {
			return
		}
		val semaphore = Semaphore(PARALLELISM)
		val results = coroutineScope {
			sources.map { source ->
				async { source to semaphore.withPermit { probe(source) } }
			}.awaitAll()
		}
		val failed = results.filter { it.second == Probe.FAILED }.map { it.first }
		val tested = results.count { it.second != Probe.SKIPPED }
		state.edit {
			putLong(KEY_LAST_CHECK, System.currentTimeMillis())
			putLong(KEY_BUNDLE_VERSION, bundleVersion)
		}
		// Nearly everything failing means the connection is at fault, not the sources
		if (tested == 0 || failed.size > tested * MAX_FAILED_SHARE) {
			Log.w(TAG, "Skipped: ${failed.size} of $tested sources failed")
			return
		}
		if (failed.isEmpty()) {
			return
		}
		sourcesRepository.get().setSourcesEnabled(failed, false)
		saveDead(deadNames + failed.map { it.name })
		Log.i(TAG, "Took away ${failed.size} broken sources: ${failed.joinToString { it.name }}")
	}

	private suspend fun probe(source: MangaSource): Probe {
		val repository = repositoryFactory.get().create(source)
		var lastError: Throwable? = null
		repeat(ATTEMPTS) {
			try {
				val list = withTimeoutOrNull(TIMEOUT_MS) {
					repository.getList(0, null, null)
				}
				if (!list.isNullOrEmpty()) {
					return Probe.WORKING
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				if (e.isNotSourceFault()) {
					return Probe.SKIPPED
				}
				lastError = e
			}
		}
		Log.d(TAG, "${source.name} does not work", lastError)
		return Probe.FAILED
	}

	private fun Throwable.isNotSourceFault(): Boolean = this is CloudFlareException
		|| this is InteractiveActionRequiredException
		|| this is AuthRequiredException
		|| this is TooManyRequestExceptions

	private fun saveDead(names: Set<String>) {
		deadNames = names
		ActiveParsers.onHiddenSourcesChanged()
		state.edit { putStringSet(KEY_DEAD, names) }
	}

	private enum class Probe { WORKING, FAILED, SKIPPED }

	companion object {

		private const val TAG = "SourcesHealthCheck"
		private const val PREFS_NAME = "sources_health"
		private const val KEY_DEAD = "dead"
		private const val KEY_LAST_CHECK = "last_check"
		private const val KEY_BUNDLE_VERSION = "bundle_version"
		private const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
		private const val TIMEOUT_MS = 40_000L
		private const val ATTEMPTS = 2
		private const val PARALLELISM = 4
		private const val MAX_FAILED_SHARE = 0.6

		/** Names of the sources this check took away for not working. */
		@Volatile
		var deadNames: Set<String> = emptySet()
			private set
	}
}
