package org.koitharu.kotatsu.extensions.data

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.parsers.util.await
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** An extension a repository offers, Mihon/Tachiyomi style (an APK that holds one or more sources). */
data class RemoteExtension(
	val name: String,
	val pkg: String,
	val apkUrl: String,
	val iconUrl: String?,
	val versionCode: Long,
	val versionName: String,
	val languages: List<String>,
	val repoName: String,
)

data class ExtensionRepo(
	val url: String,
	val name: String,
	val extensions: List<RemoteExtension>,
	val error: Throwable?,
)

/**
 * Mango: external sources. Reads extension repositories in the format Mihon uses (index.pb, or the older
 * index.min.json), downloads the extension APKs and tells which ones are installed. Adult (NSFW) extensions are
 * never listed.
 */
@Singleton
class ExtensionsRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	@BaseHttpClient private val httpClient: OkHttpClient,
) {

	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	val repoUrls: List<String>
		get() = prefs.getStringSet(KEY_REPOS, null)?.sorted() ?: listOf(DEFAULT_REPO)

	suspend fun addRepo(url: String): ExtensionRepo {
		val clean = url.trim()
		require(clean.startsWith("https://") || clean.startsWith("http://")) { "Not a link" }
		val repo = loadRepo(clean)
		repo.error?.let { throw it }
		prefs.edit { putStringSet(KEY_REPOS, (repoUrls + clean).toSet()) }
		return repo
	}

	fun removeRepo(url: String) {
		prefs.edit { putStringSet(KEY_REPOS, (repoUrls - url).toSet()) }
	}

	suspend fun loadAll(): List<ExtensionRepo> = repoUrls.map { loadRepo(it) }

	private suspend fun loadRepo(url: String): ExtensionRepo = try {
		val (name, list) = fetchIndex(url)
		ExtensionRepo(url, name, list.filterNot { isAdult(it.name) && !org.koitharu.kotatsu.account.MangoAccount.isAdminNow }.sortedBy { it.name.lowercase(Locale.ROOT) }, null)
	} catch (e: Throwable) {
		if (e is kotlinx.coroutines.CancellationException) throw e
		ExtensionRepo(url, url.substringAfter("://").substringBefore('/'), emptyList(), e)
	}

	private suspend fun fetchIndex(url: String): Pair<String, List<RemoteExtension>> {
		val path = url.substringBefore('?').lowercase(Locale.ROOT)
		return when {
			path.endsWith(".pb") || path.endsWith(".pb.gz") -> parseProto(get(url))
			path.endsWith(".json") -> parseJson(url, String(get(url)))
			else -> {
				// A repository folder: newer repositories have repo.json, older ones only index.min.json
				val base = url.trimEnd('/')
				runCatching { parseJson("$base/repo.json", String(get("$base/repo.json"))) }
					.getOrElse { parseJson("$base/index.min.json", String(get("$base/index.min.json"))) }
			}
		}
	}

	private suspend fun parseJson(url: String, body: String): Pair<String, List<RemoteExtension>> {
		val trimmed = body.trimStart()
		if (trimmed.startsWith("{")) {
			val json = JSONObject(trimmed)
			val v2 = json.optString("index_v2")
			if (v2.isNotEmpty()) {
				val (name, list) = parseProto(get(v2))
				return (json.optJSONObject("meta")?.optString("name")?.takeIf { it.isNotEmpty() } ?: name) to list
			}
			val legacy = url.substringBeforeLast('/') + "/index.min.json"
			return parseJson(legacy, String(get(legacy)))
		}
		// Legacy index.min.json: a flat list, files next to it under apk/ and icon/
		val base = url.substringBeforeLast('/')
		val repoName = base.substringAfter("://").split('/').getOrElse(1) { base }
		val array = JSONArray(trimmed)
		val list = ArrayList<RemoteExtension>(array.length())
		for (i in 0 until array.length()) {
			val o = array.getJSONObject(i)
			if (o.optInt("nsfw", 0) == 1 && !org.koitharu.kotatsu.account.MangoAccount.isAdminNow) continue
			val pkg = o.getString("pkg")
			val langs = o.optJSONArray("sources")?.let { s -> (0 until s.length()).map { s.getJSONObject(it).optString("lang") } }
			list += RemoteExtension(
				name = o.getString("name").removePrefix("Tachiyomi: "),
				pkg = pkg,
				apkUrl = "$base/apk/${o.getString("apk")}",
				iconUrl = "$base/icon/$pkg.png",
				versionCode = o.optLong("code"),
				versionName = o.optString("version"),
				languages = (langs ?: listOf(o.optString("lang"))).filter { it.isNotEmpty() }.distinct(),
				repoName = repoName,
			)
		}
		return repoName to list
	}

	/** Mihon's index.pb: a gzip-compressed protobuf message. */
	private fun parseProto(raw: ByteArray): Pair<String, List<RemoteExtension>> {
		val bytes = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
			GZIPInputStream(raw.inputStream()).use { it.readBytes() }
		} else {
			raw
		}
		var repoName = ""
		val list = ArrayList<RemoteExtension>()
		ProtoReader(bytes).forEachField { field, value ->
			when (field) {
				1 -> repoName = value.string()
				101 -> value.message().forEachField { f, ext -> if (f == 1) parseExtension(ext.message(), repoName)?.let(list::add) }
			}
		}
		return repoName to list
	}

	private fun parseExtension(r: ProtoReader, repoName: String): RemoteExtension? {
		var name = ""
		var pkg = ""
		var apk = ""
		var icon: String? = null
		var code = 0L
		var version = ""
		var rating = 0L
		val langs = LinkedHashSet<String>()
		r.forEachField { field, value ->
			when (field) {
				1 -> name = value.string()
				2 -> pkg = value.string()
				3 -> value.message().forEachField { f, v ->
					when (f) {
						1 -> apk = v.string()
						2 -> icon = v.string()
					}
				}

				5 -> code = value.varint
				6 -> version = value.string()
				7 -> rating = value.varint
				8 -> value.message().forEachField { f, v -> if (f == 3) langs += v.string() }
			}
		}
		if ((rating >= RATING_NSFW && !org.koitharu.kotatsu.account.MangoAccount.isAdminNow) || pkg.isEmpty() || apk.isEmpty()) {
			return null
		}
		return RemoteExtension(name, pkg, apk, icon, code, version, langs.toList(), repoName)
	}

	private fun isAdult(name: String): Boolean {
		val n = name.lowercase(Locale.ROOT)
		return ADULT_WORDS.any { it in n }
	}

	private suspend fun get(url: String): ByteArray {
		val request = Request.Builder().url(url).build()
		return httpClient.newCall(request).await().use { response ->
			if (!response.isSuccessful) throw IOException("HTTP ${response.code}: $url")
			response.body.bytes()
		}
	}

	suspend fun downloadApk(ext: RemoteExtension): File = withContext(Dispatchers.IO) {
		val dir = File(context.cacheDir, "extensions").apply { mkdirs() }
		dir.listFiles()?.forEach { it.delete() }
		val file = File(dir, "${ext.pkg}-${ext.versionCode}.apk")
		file.writeBytes(get(ext.apkUrl))
		file
	}

	/** The installed version code, or null when the extension is not installed. */
	fun installedVersion(pkg: String): Long? = try {
		PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(pkg, 0))
	} catch (_: PackageManager.NameNotFoundException) {
		null
	}

	private class ProtoReader(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {

		class Value(private val b: ByteArray, private val start: Int, private val length: Int, val varint: Long) {
			fun string() = String(b, start, length, Charsets.UTF_8)
			fun message() = ProtoReader(b, start, start + length)
		}

		fun forEachField(block: (Int, Value) -> Unit) {
			while (pos < end) {
				val key = readVarint()
				val field = (key ushr 3).toInt()
				when ((key and 7).toInt()) {
					0 -> block(field, Value(b, 0, 0, readVarint()))
					1 -> pos += 8
					2 -> {
						val length = readVarint().toInt()
						block(field, Value(b, pos, length, 0))
						pos += length
					}

					5 -> pos += 4
					else -> throw IOException("Bad repository index")
				}
			}
		}

		private fun readVarint(): Long {
			var result = 0L
			var shift = 0
			while (true) {
				val c = b[pos++].toInt() and 0xff
				result = result or ((c and 0x7f).toLong() shl shift)
				if (c < 0x80) return result
				shift += 7
			}
		}
	}

	companion object {

		const val DEFAULT_REPO = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
		private const val PREFS_NAME = "external_extensions"
		private const val KEY_REPOS = "repos"

		/** Content rating in index.pb: 1 safe, 2 suggestive, 3 adult. */
		private const val RATING_NSFW = 3L
		private val ADULT_WORDS = arrayOf("hentai", "porn", "xxx", "nhentai", "18+", "r18", "ecchi", "doujin")
	}
}
