package koma.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder

private val Gold = Color(0xFFE8B84A)

sealed interface Screen {
	data class Details(val manga: Manga) : Screen
	data class Reader(val manga: Manga, val chapters: List<MangaChapter>, val index: Int) : Screen
}

fun main() = application {
	Window(onCloseRequest = ::exitApplication, title = "Koma") {
		CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
			MaterialTheme(
				colorScheme = darkColorScheme(
					primary = Gold, onPrimary = Color.Black, background = Color(0xFF111114),
					surface = Color(0xFF1A1A1F), onSurface = Color(0xFFEDEDED), onBackground = Color(0xFFEDEDED),
					surfaceVariant = Color(0xFF26262C),
				),
			) {
				Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App() }
			}
		}
	}
}

@Composable
fun App() {
	val stack = remember { mutableStateListOf<Screen>() }
	var tab by remember { mutableStateOf(0) }
	var tick by remember { mutableStateOf(0) } // bumps when the library changes
	val top = stack.lastOrNull()
	when (top) {
		is Screen.Details -> DetailsScreen(top.manga, onBack = { stack.removeLast(); tick++ },
			onRead = { chapters, i -> stack.add(Screen.Reader(top.manga, chapters, i)) })
		is Screen.Reader -> ReaderScreen(top, onBack = { stack.removeLast(); tick++ },
			onChange = { i -> stack[stack.lastIndex] = top.copy(index = i) })
		null -> Row(Modifier.fillMaxSize()) {
			NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
				Spacer(Modifier.height(12.dp))
				listOf(
					Icons.Default.Explore to "استكشاف",
					Icons.Default.CollectionsBookmark to "المكتبة",
					Icons.Default.Person to "الحساب",
				).forEachIndexed { i, (icon, label) ->
					NavigationRailItem(selected = tab == i, onClick = { tab = i },
						icon = { Icon(icon, label) }, label = { Text(label) })
				}
			}
			Box(Modifier.weight(1f).fillMaxHeight()) {
				when (tab) {
					0 -> BrowseScreen(onOpen = { stack.add(Screen.Details(it)) })
					1 -> LibraryScreen(tick, onOpen = { stack.add(Screen.Details(it)) })
					else -> AccountScreen()
				}
			}
		}
	}
}

@Composable
fun Cover(url: String?, source: MangaSource, modifier: Modifier = Modifier) {
	var bmp by remember(url) { mutableStateOf<ImageBitmap?>(null) }
	LaunchedEffect(url) {
		bmp = if (url == null) null else runCatching { Images.load(url, source) }.getOrNull()
	}
	Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
		val b = bmp
		if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
		else Icon(Icons.Default.Image, null, tint = Color.Gray)
	}
}

@Composable
fun MangaGrid(items: List<Manga>, onOpen: (Manga) -> Unit, onEnd: (() -> Unit)? = null) {
	val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
	val nearEnd by remember { derivedStateOf {
		val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
		last >= items.size - 6
	} }
	LaunchedEffect(nearEnd, items.size) { if (nearEnd && onEnd != null && items.isNotEmpty()) onEnd() }
	LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), state,
		contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
		verticalArrangement = Arrangement.spacedBy(12.dp)) {
		items(items, key = { it.source.name + it.url }) { m ->
			Column(Modifier.clickable { onOpen(m) }) {
				Cover(m.coverUrl, m.source, Modifier.fillMaxWidth().aspectRatio(0.7f).clip(RoundedCornerShape(10.dp)))
				Text(m.title, Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
					style = MaterialTheme.typography.bodyMedium)
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(onOpen: (Manga) -> Unit) {
	val all = remember { Ctx.sources() }
	var source by remember { mutableStateOf(all.firstOrNull()) }
	var menu by remember { mutableStateOf(false) }
	var filterText by remember { mutableStateOf("") }
	var query by remember { mutableStateOf("") }
	var activeQuery by remember { mutableStateOf("") }
	val items = remember { mutableStateListOf<Manga>() }
	var loading by remember { mutableStateOf(false) }
	var error by remember { mutableStateOf<String?>(null) }
	var finished by remember { mutableStateOf(false) }
	var nonce by remember { mutableStateOf(0) }
	val scope = rememberCoroutineScope()

	fun loadMore() {
		val src = source ?: return
		if (loading || finished) return
		loading = true
		scope.launch {
			try {
				val page = withContext(Dispatchers.IO) {
					val p = Ctx.parser(src)
					val order = p.availableSortOrders.let { o ->
						if (SortOrder.POPULARITY in o) SortOrder.POPULARITY else o.firstOrNull() ?: SortOrder.UPDATED
					}
					p.getList(items.size, order, MangaListFilter(query = activeQuery.ifBlank { null }))
				}
				val known = items.map { it.source.name + it.url }.toHashSet()
				val fresh = page.filter { (it.source.name + it.url) !in known }
				if (fresh.isEmpty()) finished = true else items.addAll(fresh)
				error = null
			} catch (e: Throwable) {
				error = e.message ?: e.javaClass.simpleName
				finished = true
			} finally {
				loading = false
			}
		}
	}

	LaunchedEffect(source, activeQuery, nonce) {
		items.clear(); finished = false; error = null; loading = false
		loadMore()
	}

	Column(Modifier.fillMaxSize()) {
		Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			Box {
				OutlinedButton(onClick = { menu = true }) {
					Text(source?.title ?: "اختر مصدر", maxLines = 1)
					Icon(Icons.Default.ArrowDropDown, null)
				}
				DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.heightIn(max = 420.dp)) {
					OutlinedTextField(filterText, { filterText = it }, Modifier.padding(8.dp).width(260.dp),
						singleLine = true, placeholder = { Text("ابحث عن مصدر") })
					all.filter { filterText.isBlank() || it.title.contains(filterText, true) }.take(80).forEach { s ->
						DropdownMenuItem(text = { Text("${s.title}  ·  ${s.locale}") }, onClick = {
							source = s; menu = false
						})
					}
				}
			}
			OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true,
				placeholder = { Text("ابحث في المصدر") },
				trailingIcon = {
					IconButton(onClick = { activeQuery = query.trim() }) { Icon(Icons.Default.Search, "بحث") }
				})
			IconButton(onClick = { query = ""; activeQuery = ""; nonce++ }) { Icon(Icons.Default.Refresh, "تحديث") }
		}
		error?.let { Text("تعذر التحميل: $it", Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error) }
		Box(Modifier.weight(1f)) {
			MangaGrid(items, onOpen, onEnd = { loadMore() })
			if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
		}
	}
}

fun htmlToText(html: String?): String = html?.let { Jsoup.parse(it).text() }.orEmpty()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(seed: Manga, onBack: () -> Unit, onRead: (List<MangaChapter>, Int) -> Unit) {
	var manga by remember { mutableStateOf(seed) }
	var error by remember { mutableStateOf<String?>(null) }
	var loading by remember { mutableStateOf(true) }
	var fav by remember { mutableStateOf(Store.isFavourite(seed)) }
	LaunchedEffect(seed) {
		try {
			manga = withContext(Dispatchers.IO) { Ctx.parser(seed.source as ParserMangaSource).getDetails(seed) }
		} catch (e: Throwable) {
			error = e.message ?: e.javaClass.simpleName
		}
		loading = false
	}
	val chapters = manga.chapters.orEmpty()
	val last = Store.data.history.firstOrNull { it.manga.source == seed.source.name && it.manga.url == seed.url }
	Column(Modifier.fillMaxSize()) {
		TopAppBar(
			title = { Text(manga.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
			navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
			actions = {
				IconButton(onClick = { Store.toggleFavourite(manga); fav = Store.isFavourite(manga) }) {
					Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "مفضلة", tint = Gold)
				}
			},
		)
		if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
		error?.let { Text("تعذر تحميل التفاصيل: $it", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
		LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
			item {
				Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
					Cover(manga.largeCoverUrl ?: manga.coverUrl, manga.source,
						Modifier.width(170.dp).aspectRatio(0.7f).clip(RoundedCornerShape(12.dp)))
					Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
						Text(manga.title, style = MaterialTheme.typography.headlineSmall)
						if (manga.authors.isNotEmpty()) Text(manga.authors.joinToString("، "), color = Color.Gray)
						Text("المصدر: ${(manga.source as? ParserMangaSource)?.title ?: manga.source.name}", color = Color.Gray)
						FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
							manga.tags.take(12).forEach { AssistChip(onClick = {}, label = { Text(it.title) }) }
						}
						val desc = htmlToText(manga.description)
						if (desc.isNotBlank()) Text(desc, maxLines = 8, overflow = TextOverflow.Ellipsis)
						if (chapters.isNotEmpty()) {
							Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
								val ci = last?.let { h -> chapters.indexOfFirst { it.id == h.chapterId } } ?: -1
								Button(onClick = { onRead(chapters, if (ci >= 0) ci else 0) }) {
									Text(if (ci >= 0) "متابعة القراءة" else "ابدأ القراءة")
								}
							}
						}
					}
				}
				Spacer(Modifier.height(10.dp))
				Text("الفصول (${chapters.size})", style = MaterialTheme.typography.titleMedium)
			}
			items(chapters.size, key = { chapters[it].id }) { i ->
				val ch = chapters[i]
				val label = ch.title?.takeIf { it.isNotBlank() } ?: ("فصل " + ch.number.toString().removeSuffix(".0"))
				Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onRead(chapters, i) },
					color = MaterialTheme.colorScheme.surface) {
					Text(label, Modifier.padding(12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
						color = if (last?.chapterId == ch.id) Gold else Color.Unspecified)
				}
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(r: Screen.Reader, onBack: () -> Unit, onChange: (Int) -> Unit) {
	val chapter = r.chapters[r.index]
	val label = chapter.title?.takeIf { it.isNotBlank() } ?: ("فصل " + chapter.number.toString().removeSuffix(".0"))
	var pages by remember(chapter.id) { mutableStateOf<List<org.koitharu.kotatsu.parsers.model.MangaPage>>(emptyList()) }
	var loading by remember(chapter.id) { mutableStateOf(true) }
	var error by remember(chapter.id) { mutableStateOf<String?>(null) }
	val listState = rememberLazyListState()
	LaunchedEffect(chapter.id) {
		loading = true; error = null
		try {
			pages = withContext(Dispatchers.IO) { Ctx.parser(r.manga.source as ParserMangaSource).getPages(chapter) }
			Store.addHistory(r.manga, chapter.id, label)
			listState.scrollToItem(0)
		} catch (e: Throwable) {
			error = e.message ?: e.javaClass.simpleName
		}
		loading = false
	}
	Column(Modifier.fillMaxSize()) {
		TopAppBar(
			title = { Text("${r.manga.title} · $label", maxLines = 1, overflow = TextOverflow.Ellipsis) },
			navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
			actions = {
				// chapters are listed oldest first, so the next one is index + 1
				IconButton(enabled = r.index > 0, onClick = { onChange(r.index - 1) }) { Icon(Icons.Default.SkipPrevious, "السابق") }
				IconButton(enabled = r.index < r.chapters.lastIndex, onClick = { onChange(r.index + 1) }) { Icon(Icons.Default.SkipNext, "التالي") }
			},
		)
		if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
		error?.let { Text("تعذر تحميل الفصل: $it", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
		LazyColumn(Modifier.fillMaxSize(), state = listState, horizontalAlignment = Alignment.CenterHorizontally) {
			items(pages.size, key = { pages[it].id }) { i ->
				PageImage(r.manga, pages[i])
			}
			item {
				if (pages.isNotEmpty() && r.index < r.chapters.lastIndex) {
					Button(onClick = { onChange(r.index + 1) }, Modifier.padding(24.dp)) { Text("الفصل التالي") }
				}
			}
		}
	}
}

@Composable
fun PageImage(manga: Manga, page: org.koitharu.kotatsu.parsers.model.MangaPage) {
	var bmp by remember(page.id) { mutableStateOf<ImageBitmap?>(null) }
	var failed by remember(page.id) { mutableStateOf<String?>(null) }
	var retry by remember(page.id) { mutableStateOf(0) }
	LaunchedEffect(page.id, retry) {
		failed = null
		try {
			val url = withContext(Dispatchers.IO) { Ctx.parser(manga.source as ParserMangaSource).getPageUrl(page) }
			bmp = Images.load(url, manga.source)
		} catch (e: Throwable) {
			failed = e.message ?: e.javaClass.simpleName
		}
	}
	val b = bmp
	Box(Modifier.widthIn(max = 900.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
		when {
			b != null -> Image(b, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
			failed != null -> TextButton(onClick = { retry++ }, Modifier.padding(40.dp)) { Text("تعذر تحميل الصفحة — إعادة المحاولة") }
			else -> Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
		}
	}
}

@Composable
fun LibraryScreen(tick: Int, onOpen: (Manga) -> Unit) {
	var tab by remember { mutableStateOf(0) }
	val data = remember(tick, tab) { Store.data }
	Column(Modifier.fillMaxSize()) {
		TabRow(selectedTabIndex = tab) {
			Tab(tab == 0, { tab = 0 }, text = { Text("المفضلة (${data.favourites.size})") })
			Tab(tab == 1, { tab = 1 }, text = { Text("السجل (${data.history.size})") })
		}
		val list = if (tab == 0) data.favourites else data.history.map { it.manga }
		val mangas = remember(list) { list.mapNotNull { it.toManga() } }
		if (mangas.isEmpty()) {
			Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
				Text(if (tab == 0) "ما فيش مفضلة لسه" else "السجل فاضي", color = Color.Gray)
			}
		} else MangaGrid(mangas, onOpen)
	}
}

@Composable
fun AccountScreen() {
	var data by remember { mutableStateOf(Store.data) }
	var user by remember { mutableStateOf("") }
	var pass by remember { mutableStateOf("") }
	var busy by remember { mutableStateOf(false) }
	var msg by remember { mutableStateOf<String?>(null) }
	val scope = rememberCoroutineScope()
	Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
		Text("الحساب", style = MaterialTheme.typography.headlineMedium)
		if (data.token != null) {
			Text("مسجل الدخول باسم: ${data.username}")
			Text(if (data.admin) "المسؤول" else if (data.pro) "مشترك برو" else "حساب مجاني", color = if (data.pro || data.admin) Gold else Color.Gray)
			Button(onClick = { scope.launch { Api.logout(); data = Store.data } }) { Text("تسجيل الخروج") }
		} else {
			OutlinedTextField(user, { user = it }, Modifier.width(320.dp), singleLine = true, label = { Text("اسم المستخدم") })
			OutlinedTextField(pass, { pass = it }, Modifier.width(320.dp), singleLine = true, label = { Text("كلمة المرور") },
				visualTransformation = PasswordVisualTransformation())
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				for ((label, path) in listOf("دخول" to "/api/login", "إنشاء حساب" to "/api/register")) {
					Button(enabled = !busy && user.isNotBlank() && pass.isNotBlank(), onClick = {
						busy = true; msg = null
						scope.launch {
							try { Api.auth(path, user.trim(), pass); data = Store.data; pass = "" }
							catch (e: Throwable) { msg = e.message ?: "فشل الاتصال" }
							busy = false
						}
					}) { Text(label) }
				}
			}
			msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
		}
		Spacer(Modifier.height(8.dp))
		Text("المفضلة والسجل محفوظين على الجهاز ده. مزامنتهم مع نسخة الموبايل هتتضاف في تحديث جاي.", color = Color.Gray)
	}
}
