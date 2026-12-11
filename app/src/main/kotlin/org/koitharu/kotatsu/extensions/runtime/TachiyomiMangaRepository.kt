package org.koitharu.kotatsu.extensions.runtime

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.koitharu.kotatsu.core.cache.MemoryContentCache
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap

/**
 * Mango: shows a Mihon / Tachiyomi source through Mango's own screens: lists, details, reader and downloads.
 *
 * Mango asks for lists by offset while these sources work in numbered pages, so the pages already handed out are
 * remembered per list to know which one comes next.
 */
class TachiyomiMangaRepository(
	override val source: TachiyomiMangaSource,
	private val runtime: ExtensionsRuntime,
	cache: MemoryContentCache,
) : CachingMangaRepository(cache) {

	private val catalogue: CatalogueSource
		get() = runtime.findSource(source.sourceId)
			?: throw IllegalStateException("The extension of this source is not installed")

	/**
	 * Many sources only know their genres after the first request. This goes up whenever the source's filters
	 * changed, so the filter sheet asks for them again and shows the source's own list, as Mihon does.
	 */
	val filterRevision = kotlinx.coroutines.flow.MutableStateFlow(0)

	@Volatile
	private var filterCount = -1

	private fun refreshFilters() {
		val count = runCatching { TachiyomiFilters.toTags(catalogue.getFilterList(), source).size }.getOrNull() ?: return
		if (count != filterCount) {
			filterCount = count
			filterRevision.value++
		}
	}

	private val paging = ConcurrentHashMap<String, Paging>()
	private val mangaMemo = ConcurrentHashMap<String, JsonObject>()
	private val chapterMemo = ConcurrentHashMap<String, JsonObject>()

	private class Paging(var loaded: Int, var nextPage: Int, var hasNext: Boolean)

	override val sortOrders: Set<SortOrder>
		get() = runCatching {
			if (catalogue.supportsLatest) EnumSet.of(SortOrder.POPULARITY, SortOrder.UPDATED) else EnumSet.of(SortOrder.POPULARITY)
		}.getOrDefault(EnumSet.of(SortOrder.POPULARITY))

	override val filterCapabilities: MangaListFilterCapabilities
		get() = MangaListFilterCapabilities(
			isMultipleTagsSupported = true,
			isTagsExclusionSupported = true,
			isSearchSupported = true,
			isSearchWithFiltersSupported = true,
		)

	override var defaultSortOrder: SortOrder
		get() = SortOrder.POPULARITY
		set(value) = Unit

	override suspend fun getFilterOptions(): MangaListFilterOptions = withContext(Dispatchers.IO) {
		MangaListFilterOptions(
			availableTags = runCatching { TachiyomiFilters.toTags(catalogue.getFilterList(), source) }
				.getOrDefault(emptySet()),
		)
	}

	/** The source's filters as it lays them out, to be drawn the way Mihon draws them. */
	suspend fun describeFilters(): List<FilterNode> = withContext(Dispatchers.IO) {
		TachiyomiFilters.describe(catalogue.getFilterList(), source)
	}

	override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> =
		withContext(Dispatchers.IO) {
			val query = filter?.query?.trim().orEmpty()
			// the source's own filters, chosen as tags in Mango's filter sheet
			val filterList = filter?.takeIf { it.tags.isNotEmpty() || it.tagsExclude.isNotEmpty() }?.let { f ->
				runCatching { catalogue.getFilterList() }.getOrNull()?.takeIf { TachiyomiFilters.apply(it, f) }
			}
			val mode = when {
				filterList != null && filter != null -> "filter:$query:" +
					filter.tags.joinToString(",") { it.key } + "|" + filter.tagsExclude.joinToString(",") { it.key }
				query.isNotEmpty() -> "search:$query"
				order == SortOrder.UPDATED -> "latest"
				else -> "popular"
			}
			val state = if (offset == 0) {
				Paging(0, 1, true).also { paging[mode] = it }
			} else {
				paging[mode]?.takeIf { it.loaded == offset } ?: return@withContext emptyList()
			}
			if (!state.hasNext) return@withContext emptyList()
			val page = state.nextPage
			val result = withSource {
				when {
					filterList != null -> catalogue.getSearchManga(page, query, filterList)
					query.isNotEmpty() -> catalogue.getSearchManga(page, query, catalogue.getFilterList())
					order == SortOrder.UPDATED -> catalogue.getLatestUpdates(page)
					else -> catalogue.getPopularManga(page)
				}
			}
			val list = result.mangas.map { it.toManga() }
			state.loaded += list.size
			state.nextPage = page + 1
			state.hasNext = result.hasNextPage && list.isNotEmpty()
			refreshFilters()
			list
		}

	override suspend fun getDetailsImpl(manga: Manga): Manga = withContext(Dispatchers.IO) {
		val update = withSource {
			catalogue.getMangaUpdate(manga.toSManga(), emptyList(), fetchDetails = true, fetchChapters = true)
		}
		val details = update.manga
		// like Mihon and Usagi: the details often come back without the url and title, which stay those of the list
		if (details.safeUrl().isEmpty()) details.url = manga.url
		if (details.safeTitle().isEmpty()) details.title = manga.title
		val mangaUrl = details.url
		val chapters = update.chapters.map { ch ->
			val chUrl = runCatching { ch.url }.getOrDefault("")
			runCatching { chapterMemo[chUrl] = ch.memo }
			MangaChapter(
				id = uid("$mangaUrl|$chUrl"),
				title = runCatching { ch.name }.getOrNull(),
				number = ch.chapter_number.takeIf { it >= 0f } ?: 0f,
				volume = 0,
				url = chUrl,
				scanlator = ch.scanlator,
				uploadDate = ch.date_upload,
				branch = null,
				source = source,
			)
		}.reversed() // these sources list the newest chapter first, Mango the other way round
		details.toManga(fallback = manga, chapters = chapters)
	}

	override suspend fun getPagesImpl(chapter: MangaChapter): List<MangaPage> = withContext(Dispatchers.IO) {
		val sChapter = SChapter.create().apply {
			url = chapter.url
			name = chapter.title.orEmpty()
			chapterMemo[chapter.url]?.let { memo = it }
		}
		withSource { catalogue.getPageList(sChapter) }.mapIndexed { index, page ->
			val imageUrl = page.imageUrl
			if (!imageUrl.isNullOrEmpty()) remember(page)
			MangaPage(
				id = uid("${chapter.url}|$index"),
				url = if (imageUrl.isNullOrEmpty()) "$PAGE_PREFIX$index|${page.url}" else imageUrl,
				preview = null,
				source = source,
			)
		}
	}

	override suspend fun getPageUrl(page: MangaPage): String {
		if (!page.url.startsWith(PAGE_PREFIX)) return page.url
		val (index, url) = page.url.removePrefix(PAGE_PREFIX).split('|', limit = 2)
		val http = catalogue as? HttpSource ?: return url
		return withContext(Dispatchers.IO) {
			withSource {
				val p = Page(index.toInt(), url)
				http.getImageUrl(p).also { p.imageUrl = it; remember(p) }
			}
		}
	}

	override suspend fun getRelatedMangaImpl(seed: Manga): List<Manga> = emptyList()

	private fun SManga.safeUrl(): String = runCatching { url }.getOrDefault("")

	private fun SManga.safeTitle(): String = runCatching { title }.getOrDefault("")

	private fun SManga.toManga(fallback: Manga? = null, chapters: List<MangaChapter>? = fallback?.chapters): Manga {
		if (safeUrl().isEmpty()) url = fallback?.url.orEmpty()
		if (safeTitle().isEmpty()) title = fallback?.title.orEmpty()
		runCatching { mangaMemo[url] = memo }
		val http = runCatching { catalogue as? HttpSource }.getOrNull()
		val publicUrl = runCatching { http?.getMangaUrl(this) }.getOrNull() ?: fallback?.publicUrl ?: url
		return Manga(
			id = fallback?.id ?: uid(url),
			title = title.ifBlank { fallback?.title.orEmpty() },
			altTitles = fallback?.altTitles.orEmpty(),
			url = url.ifEmpty { fallback?.url.orEmpty() },
			publicUrl = publicUrl,
			rating = fallback?.rating ?: -1f,
			contentRating = null,
			coverUrl = thumbnail_url ?: fallback?.coverUrl,
			tags = genre?.split(',')
				?.map { it.trim() }
				?.filter { it.isNotEmpty() }
				?.mapTo(LinkedHashSet()) { MangaTag(key = it, title = it, source = source) }
				?: fallback?.tags.orEmpty(),
			state = when (status) {
				SManga.ONGOING -> MangaState.ONGOING
				SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> MangaState.FINISHED
				SManga.CANCELLED -> MangaState.ABANDONED
				SManga.ON_HIATUS -> MangaState.PAUSED
				else -> fallback?.state
			},
			authors = setOfNotNull(author?.trim()?.takeIf { it.isNotEmpty() }, artist?.trim()?.takeIf { it.isNotEmpty() })
				.ifEmpty { fallback?.authors.orEmpty() },
			largeCoverUrl = fallback?.largeCoverUrl,
			description = description ?: fallback?.description,
			chapters = chapters,
			source = source,
		)
	}

	private fun Manga.toSManga(): SManga = SManga.create().also {
		it.url = url
		it.title = title
		it.thumbnail_url = coverUrl
		mangaMemo[url]?.let { memo -> it.memo = memo }
	}

	/**
	 * Errors from inside the extension come without a source; Cloudflare ones get this source, so Mango's
	 * "solve captcha" screen opens the right site, and wrapped ones are unwrapped.
	 */
	private inline fun <T> withSource(block: () -> T): T = try {
		block()
	} catch (e: Throwable) {
		val cause = generateSequence(e) { it.cause }.take(4).firstOrNull { it is CloudFlareProtectedException }
		if (cause is CloudFlareProtectedException && cause.source != source) {
			throw CloudFlareProtectedException(cause.url, source, cause.headers)
		}
		throw (cause ?: e)
	}

	private fun uid(key: String): Long {
		var h = 1125899906842597L
		val s = "${source.sourceId}|$key"
		for (c in s) h = 31 * h + c.code
		return h
	}

	companion object {
		private const val PAGE_PREFIX = "tachiyomi-page:"

		/**
		 * The source's own page for an image url, so the image is fetched the way the source asks for it (its
		 * referer and headers), when reading as when downloading.
		 */
		private val pages = object : LinkedHashMap<String, Page>(256, 0.75f, true) {
			override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?) = size > 2000
		}

		private fun remember(page: Page) {
			val url = page.imageUrl ?: return
			synchronized(pages) { pages[url] = page }
		}

		fun pageFor(imageUrl: String): Page = synchronized(pages) { pages[imageUrl] }
			?: Page(0, "", imageUrl)
	}
}
