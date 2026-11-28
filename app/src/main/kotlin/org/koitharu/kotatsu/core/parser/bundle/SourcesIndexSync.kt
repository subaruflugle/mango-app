package org.koitharu.kotatsu.core.parser.bundle

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.parsers.util.await
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mango: keeps the list of sources in step with the published sources index, without the user doing anything.
 *
 * The index says, for every site, where it lives now and whether it works. From it the app takes:
 * - sites marked broken are hidden like any other broken source
 * - a site that moved to a new address is used at that address, unless the user picked an address themselves
 *
 * The index has no parser code, so it cannot add new sites: those arrive with the parsers updates, see [ParsersUpdater].
 * Anything that goes wrong here leaves the app as it was.
 */
@Singleton
class SourcesIndexSync @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
	@BaseHttpClient private val httpClient: Lazy<OkHttpClient>,
) {

	private val state: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	init {
		brokenNames = state.getStringSet(KEY_BROKEN, null).orEmpty().toSet()
	}

	fun start() {
		if (!state.contains(KEY_BROKEN)) {
			// Never synced yet: start from the index that came with the app, so dead sources are gone from the start
			processLifecycleScope.launch(Dispatchers.IO) {
				try {
					val body = context.assets.open(BUNDLED_INDEX).bufferedReader().use { it.readText() }
					applyIndex(body)
				} catch (e: CancellationException) {
					throw e
				} catch (e: Throwable) {
					Log.w(TAG, "Bundled sources index not applied", e)
				}
			}
		}
		if (!settings.isParsersAutoUpdateEnabled) {
			return
		}
		val now = System.currentTimeMillis()
		if (now - state.getLong(KEY_LAST_SYNC, 0L) < SYNC_INTERVAL_MS) {
			return
		}
		processLifecycleScope.launch(Dispatchers.IO) {
			try {
				sync()
				state.edit { putLong(KEY_LAST_SYNC, System.currentTimeMillis()) }
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				Log.w(TAG, "Sources index sync failed", e)
			}
		}
	}

	private suspend fun sync() {
		val request = Request.Builder()
			.url(INDEX_URL)
			.cacheControl(CacheControl.FORCE_NETWORK)
			.build()
		val client = httpClient.get().newBuilder().callTimeout(60, TimeUnit.SECONDS).build()
		val body = client.newCall(request).await().use { response ->
			if (!response.isSuccessful) {
				return
			}
			response.body.string()
		}
		applyIndex(body)
	}

	private fun applyIndex(body: String) {
		val sites = parseSites(body)
		if (sites.length() == 0) {
			return
		}
		// Sources are matched by their title and language, which is how the index names them
		val byKey = ActiveParsers.sources.associateBy { key(it.title, it.locale) }
		val broken = HashSet<String>()
		val matched = HashSet<String>()
		val synced = state.getStringSet(KEY_SYNCED_DOMAINS, null).orEmpty().associate {
			it.substringBefore('=') to it.substringAfter('=')
		}.toMutableMap()
		for (i in 0 until sites.length()) {
			val site = sites.optJSONObject(i) ?: continue
			val source = byKey[key(site.optString("name"), site.optString("lang"))] ?: continue
			matched += source.name
			if (site.optBoolean("isBroken", false)) {
				broken += source.name
			}
			val host = hostOf(site.optString("url")) ?: continue
			val prefs = context.getSharedPreferences(source.name.replace(File.separatorChar, '$'), Context.MODE_PRIVATE)
			val current = prefs.getString(KEY_DOMAIN, null)
			// Never overwrite an address the user chose: only one that is unset, or that came from here
			if (current.isNullOrEmpty() || current == synced[source.name]) {
				if (current != host) {
					prefs.edit { putString(KEY_DOMAIN, host) }
				}
				synced[source.name] = host
			}
		}
		// A source the index no longer lists was deleted upstream. Only trusted when the index matches the app's
		// sources well, so that a renamed index never takes working sources away
		val all = ActiveParsers.sources
		if (all.isNotEmpty() && matched.size >= all.size * MIN_MATCHED_SHARE) {
			all.filterNot { it.name in matched }.mapTo(broken) { it.name }
		}
		brokenNames = broken.toSet()
		ActiveParsers.onHiddenSourcesChanged()
		state.edit {
			putStringSet(KEY_BROKEN, broken)
			putStringSet(KEY_SYNCED_DOMAINS, synced.mapTo(HashSet()) { (k, v) -> "$k=$v" })
		}
		Log.i(TAG, "Sources index: ${sites.length()} sites, ${broken.size} broken")
	}

	private fun parseSites(body: String): JSONArray {
		val trimmed = body.trimStart()
		return if (trimmed.startsWith("[")) {
			JSONArray(trimmed)
		} else {
			JSONObject(trimmed).optJSONArray("sites") ?: JSONArray()
		}
	}

	private fun key(title: String, lang: String?) =
		title.trim().lowercase(Locale.ROOT) + "|" + lang.orEmpty().trim().lowercase(Locale.ROOT)

	private fun hostOf(url: String): String? {
		if (url.isBlank()) return null
		val host = url.trim().substringAfter("://").substringBefore('/').substringBefore('?').trim()
		return host.takeIf { it.isNotEmpty() && '.' in it && ' ' !in it }
	}

	companion object {

		private const val TAG = "SourcesIndexSync"
		private const val INDEX_URL = "https://kotatsu-83g.pages.dev/kotatsu/kotatsu-parsers-redo.json"
		private const val PREFS_NAME = "sources_index"
		private const val KEY_LAST_SYNC = "last_sync"
		private const val KEY_BROKEN = "broken"
		private const val KEY_SYNCED_DOMAINS = "synced_domains"
		private const val KEY_DOMAIN = "domain"
		private const val BUNDLED_INDEX = "sources_index.json"
		private const val MIN_MATCHED_SHARE = 0.8
		private const val SYNC_INTERVAL_MS = 6L * 60 * 60 * 1000

		/** Names of the sources the index says are broken, as of the last sync. */
		@Volatile
		var brokenNames: Set<String> = emptySet()
			private set
	}
}
