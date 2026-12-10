package koma.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.Image
import org.json.JSONObject
import org.koitharu.kotatsu.parsers.DirectParsersAccess
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.bitmap.Rect
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

const val USER_AGENT =
	"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
const val SERVER = "https://mango-accounts.adhm60160.workers.dev"

class MemoryCookieJar : CookieJar {
	private val cache = ConcurrentHashMap<String, Cookie>()
	override fun loadForRequest(url: HttpUrl): List<Cookie> {
		val now = System.currentTimeMillis()
		return cache.values.filter { it.matches(url) && it.expiresAt >= now }
	}

	override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
		cookies.forEach { cache[it.domain + "|" + it.path + "|" + it.name] = it }
	}
}

class AwtBitmap(val image: BufferedImage) : Bitmap {
	override val width: Int get() = image.width
	override val height: Int get() = image.height
	override fun drawBitmap(sourceBitmap: Bitmap, src: Rect, dst: Rect) {
		val g = image.createGraphics()
		val sub = (sourceBitmap as AwtBitmap).image.getSubimage(src.left, src.top, src.width, src.height)
		g.drawImage(sub, dst.left, dst.top, dst.width, dst.height, null)
		g.dispose()
	}

	fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
}

@OptIn(DirectParsersAccess::class)
object Ctx : MangaLoaderContext() {

	private val parserCache = ConcurrentHashMap<String, MangaParser>()

	override val cookieJar: CookieJar = MemoryCookieJar()

	override val parsers: ParsersBundle get() = ParsersBundleImpl

	fun parser(source: ParserMangaSource): MangaParser =
		parserCache.getOrPut(source.name) { newParserInstance(source) }

	override val httpClient: OkHttpClient = OkHttpClient.Builder()
		.cookieJar(cookieJar)
		.addInterceptor(HeadersInterceptor())
		.connectTimeout(20, TimeUnit.SECONDS)
		.readTimeout(60, TimeUnit.SECONDS)
		.writeTimeout(20, TimeUnit.SECONDS)
		.build()

	private class HeadersInterceptor : Interceptor {
		override fun intercept(chain: Interceptor.Chain): Response {
			val request = chain.request()
			val source = request.tag(MangaSource::class.java)
			val parser = if (source is ParserMangaSource) runCatching { parser(source) }.getOrNull() else null
			val headers = request.headers.newBuilder()
			if (headers["Referer"] == null && parser != null) headers["Referer"] = "https://${parser.domain}/"
			val newRequest = request.newBuilder().headers(headers.build()).build()
			return if (parser is Interceptor) {
				parser.intercept(ProxyChain(chain, newRequest))
			} else {
				chain.proceed(newRequest)
			}
		}
	}

	private class ProxyChain(
		private val delegate: Interceptor.Chain,
		private val req: Request,
	) : Interceptor.Chain by delegate {
		override fun request(): Request = req
	}

	@Deprecated("Provide a base url")
	override suspend fun evaluateJs(script: String): String? =
		throw UnsupportedOperationException("JS is not supported on desktop")

	override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? =
		throw UnsupportedOperationException("JS is not supported on desktop")

	override fun getConfig(source: MangaSource): MangaSourceConfig = object : MangaSourceConfig {
		override fun <T> get(key: ConfigKey<T>): T = key.defaultValue
	}

	override fun getDefaultUserAgent(): String = USER_AGENT

	override fun redrawImageResponse(response: Response, redraw: (Bitmap) -> Bitmap): Response {
		val src = response.body.byteStream().use(ImageIO::read)
		checkNotNull(src) { "Cannot decode image" }
		val out = redraw(AwtBitmap(src)) as AwtBitmap
		return response.newBuilder().body(out.png().toResponseBody("image/png".toMediaTypeOrNull())).build()
	}

	override fun createBitmap(width: Int, height: Int): Bitmap =
		AwtBitmap(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB))

	/** The sources shown: working ones, with no adult sources. Arabic first, then English, then the rest. */
	fun sources(): List<ParserMangaSource> = parsers.sources
		.filter { !it.isBroken && it.contentType != ContentType.HENTAI }
		.sortedWith(compareBy({ rank(it.locale) }, { it.title.lowercase() }))

	private fun rank(locale: String) = when (locale) {
		"ar" -> 0
		"en" -> 1
		"" -> 2
		else -> 3
	}
}

object Images {
	private val cache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 150
	}

	suspend fun load(url: String, source: MangaSource): ImageBitmap {
		synchronized(cache) { cache[url] }?.let { return it }
		val bmp = withContext(Dispatchers.IO) {
			val req = Request.Builder().url(url).tag(MangaSource::class.java, source).build()
			Ctx.httpClient.newCall(req).execute().use { resp ->
				check(resp.isSuccessful) { "HTTP ${resp.code}" }
				Image.makeFromEncoded(resp.body.bytes()).toComposeImageBitmap()
			}
		}
		synchronized(cache) { cache[url] = bmp }
		return bmp
	}
}

@Serializable
data class SavedManga(
	val id: Long,
	val source: String,
	val url: String,
	val publicUrl: String,
	val title: String,
	val cover: String?,
)

@Serializable
data class HistoryEntry(
	val manga: SavedManga,
	val chapterId: Long,
	val chapterName: String,
	val time: Long,
)

@Serializable
data class StoreData(
	val favourites: List<SavedManga> = emptyList(),
	val history: List<HistoryEntry> = emptyList(),
	val token: String? = null,
	val username: String? = null,
	val pro: Boolean = false,
	val admin: Boolean = false,
)

object Store {
	private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
	private val file: File by lazy {
		val base = System.getenv("APPDATA")?.let(::File) ?: File(System.getProperty("user.home"))
		File(base, "Koma").also { it.mkdirs() }.resolve("data.json")
	}
	var data: StoreData = runCatching { json.decodeFromString<StoreData>(file.readText()) }.getOrDefault(StoreData())
		private set

	fun update(block: (StoreData) -> StoreData) {
		data = block(data)
		runCatching { file.writeText(json.encodeToString(data)) }
	}

	fun isFavourite(m: Manga) = data.favourites.any { it.source == m.source.name && it.url == m.url }

	fun toggleFavourite(m: Manga) = update { d ->
		if (isFavourite(m)) d.copy(favourites = d.favourites.filterNot { it.source == m.source.name && it.url == m.url })
		else d.copy(favourites = listOf(m.toSaved()) + d.favourites)
	}

	fun addHistory(m: Manga, chapterId: Long, chapterName: String) = update { d ->
		val entry = HistoryEntry(m.toSaved(), chapterId, chapterName, System.currentTimeMillis())
		d.copy(history = (listOf(entry) + d.history.filterNot { it.manga.source == entry.manga.source && it.manga.url == entry.manga.url }).take(200))
	}
}

fun Manga.toSaved() = SavedManga(id, source.name, url, publicUrl, title, coverUrl)

fun SavedManga.toManga(): Manga? {
	val src = Ctx.parsers.findSource(source) ?: return null
	return Manga(
		id = id, title = title, altTitles = emptySet(), url = url, publicUrl = publicUrl,
		rating = -1f, contentRating = null, coverUrl = cover, tags = emptySet(), state = null,
		authors = emptySet(), source = src,
	)
}

class ApiException(message: String) : Exception(message)

object Api {
	private val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

	private fun call(path: String, body: JSONObject?, token: String? = null): JSONObject {
		val b = Request.Builder().url(SERVER + path).header("User-Agent", "Koma-Desktop/1.0")
		if (token != null) b.header("Authorization", "Bearer $token")
		if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
		client.newCall(b.build()).execute().use { r ->
			val text = r.body.string()
			val obj = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
			if (!r.isSuccessful) throw ApiException(obj.optString("error").ifBlank { "HTTP ${r.code}" })
			return obj
		}
	}

	suspend fun auth(path: String, user: String, pass: String) = withContext(Dispatchers.IO) {
		val res = call(path, JSONObject().put("username", user).put("password", pass))
		val u = res.getJSONObject("user")
		Store.update {
			it.copy(
				token = res.getString("token"),
				username = u.optString("username"),
				pro = u.optBoolean("pro"),
				admin = u.optBoolean("isAdmin"),
			)
		}
	}

	suspend fun logout() = withContext(Dispatchers.IO) {
		val t = Store.data.token
		if (t != null) runCatching { call("/api/logout", JSONObject(), t) }
		Store.update { it.copy(token = null, username = null, pro = false, admin = false) }
	}
}
