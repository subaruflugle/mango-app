package org.koitharu.kotatsu.extensions.runtime

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.exceptions.CloudFlareException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mango: checks the sources of the installed extensions by opening their first page of popular titles. A source
 * that cannot do that is marked broken for that version of its extension, so it is hidden and its extension can be
 * removed; a newer version of the extension is checked again.
 *
 * Not counted as broken: Cloudflare and other "open in browser" checks, and no internet at all.
 */
@Singleton
class ExtensionsHealth @Inject constructor(
	@ApplicationContext context: Context,
	private val runtime: ExtensionsRuntime,
) {

	private val prefs = context.getSharedPreferences("external_extensions_health", Context.MODE_PRIVATE)

	/** Broken sources: id of the source → "package:versionCode" it was checked with. */
	fun isBroken(ext: InstalledExtension, sourceId: Long): Boolean =
		prefs.getString(sourceId.toString(), null) == key(ext)

	/** Every source of the extension is broken, or it does not load at all. */
	fun isExtensionBroken(ext: InstalledExtension): Boolean =
		ext.error != null || (ext.sources.isNotEmpty() && ext.sources.all { isBroken(ext, it.id) })

	/** Package versions that turned out broken, so the list of extensions to install can leave them out. */
	fun isBrokenVersion(pkg: String, versionCode: Long): Boolean =
		prefs.getBoolean("ext:$pkg:$versionCode", false)

	/** Checks the sources not checked yet for their current version; returns true if something new was found. */
	suspend fun check(extensions: List<InstalledExtension>): Boolean = coroutineScope {
		val semaphore = Semaphore(PARALLELISM)
		val checks = extensions.filter { it.error == null }.flatMap { ext ->
			ext.sources.filter { prefs.getString("ok:${it.id}", null) != key(ext) && !isBroken(ext, it.id) }
				.map { source ->
					async(Dispatchers.IO) {
						semaphore.withPermit { Triple(ext, source.id, probe(source)) }
					}
				}
		}
		val results = checks.awaitAll()
		if (results.isEmpty()) return@coroutineScope false
		// most of them failing at once means the connection, not the sources
		if (results.size >= 3 && results.count { it.third == false } * 10 > results.size * 6) return@coroutineScope false
		val editor = prefs.edit()
		var changed = false
		for ((ext, id, ok) in results) {
			when (ok) {
				true -> editor.putString("ok:$id", key(ext))
				false -> {
					editor.putString(id.toString(), key(ext))
					changed = true
				}

				null -> Unit // could not tell, try again next time
			}
		}
		extensions.filter { it.error != null }.forEach { editor.putBoolean("ext:${it.pkg}:${it.versionCode}", true) }
		editor.apply()
		for (ext in extensions) {
			if (isExtensionBroken(ext)) prefs.edit().putBoolean("ext:${ext.pkg}:${ext.versionCode}", true).apply()
		}
		changed
	}

	/** true works, false broken, null unknown (offline, Cloudflare, timeout). */
	private suspend fun probe(source: eu.kanade.tachiyomi.source.CatalogueSource): Boolean? {
		repeat(ATTEMPTS) { attempt ->
			val result = withTimeoutOrNull(TIMEOUT_MS) {
				try {
					runInterruptible { source.getPopularManga(1) }
					true
				} catch (e: CancellationException) {
					throw e
				} catch (e: Throwable) {
					val cause = generateSequence(e) { it.cause }.take(5).toList()
					when {
						cause.any { it is CloudFlareException } -> null
						cause.any { it is UnknownHostException && attempt == 0 } -> null
						cause.any { it is SocketTimeoutException || it is InterruptedIOException } -> null
						else -> {
							Log.w(TAG, "${source.name} is broken", e)
							false
						}
					}
				}
			}
			if (result == true) return true
			if (result == false && attempt == ATTEMPTS - 1) return false
		}
		return null
	}

	private fun key(ext: InstalledExtension) = "${ext.pkg}:${ext.versionCode}"

	private companion object {
		const val TAG = "ExtensionsHealth"
		const val PARALLELISM = 4
		const val ATTEMPTS = 2
		const val TIMEOUT_MS = 40_000L
	}
}
