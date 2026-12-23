package com.animefire.km.ui

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.animefire.km.data.*
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
private fun <T> loading(vararg keys: Any?, block: suspend () -> T): Pair<Load<T>, () -> Unit> {
    var n by remember { mutableIntStateOf(0) }
    var st by remember(*keys) { mutableStateOf<Load<T>>(Load.Loading) }
    LaunchedEffect(*keys, n) {
        st = Load.Loading
        st = try { Load.Ok(block()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { Load.Fail }
    }
    return st to { n++ }
}

private fun card(m: MangaItem) = MediaCard("manga", m.slug, m.title, m.cover, badge = m.chapterName)
private fun open(m: MangaItem) = "manga/" + Uri.encode(m.slug)
private fun read(slug: String, ch: String) = "read/${Uri.encode(slug)}/${Uri.encode(ch)}"

@Composable
fun MangaScreen(vm: AppViewModel, go: (String) -> Unit) {
    val ctx = LocalContext.current
    val src = remember { MangaSource(vm.repo.client) }
    val data by remember { MangaStore(ctx.applicationContext).data }.collectAsState(MangaData())
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    val (st, retry) = loading(tab, query, page) {
        if (query.isNotBlank()) { delay(400); src.search(query.trim()) }
        else if (tab < 2) src.browse(tab == 1, page) else emptyList()
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 14.dp), singleLine = true, placeholder = { Text("ابحث في المانجا") })
        LazyRow(contentPadding = PaddingValues(14.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(listOf("الأحدث", "الأشهر", "المفضلة", "متابعة القراءة")) { i, t ->
                Chip(t, selected = tab == i && query.isBlank()) { tab = i; page = 1; query = "" }
            }
        }
        val grid: @Composable (List<MangaItem>) -> Unit = { list ->
            if (list.isEmpty()) EmptyBox("لا يوجد محتوى بعد")
            else LazyVerticalGrid(GridCells.Adaptive(104.dp), contentPadding = PaddingValues(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.slug }) { m ->
                    PosterCard(card(m), { go(if (tab == 3 && query.isBlank()) read(m.slug, m.chapter) else open(m)) })
                }
                if (query.isBlank() && tab < 2) item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton({ page-- }, enabled = page > 1) { Text("السابق") }
                        TextButton({ page++ }) { Text("التالي") }
                    }
                }
            }
        }
        if (query.isBlank() && tab >= 2) grid(if (tab == 2) data.fav else data.hist) else LoadBox(st, retry) { grid(it) }
    }
}

@Composable
fun MangaDetailScreen(vm: AppViewModel, slug: String, go: (String) -> Unit, onTitle: (String) -> Unit) {
    val ctx = LocalContext.current
    val af = LocalAf.current
    val scope = rememberCoroutineScope()
    val src = remember { MangaSource(vm.repo.client) }
    val store = remember { MangaStore(ctx.applicationContext) }
    val data by store.data.collectAsState(MangaData())
    val (st, retry) = loading(slug) { src.info(slug).first to src.chapters(slug) }
    LoadBox(st, retry) { (info, chapters) ->
        val m = info.item
        SideEffect { onTitle(m.title) }
        val fav = data.fav.any { it.slug == slug }
        val last = data.hist.find { it.slug == slug }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Poster(m.cover, slug, Modifier.width(150.dp).aspectRatio(2f / 3f).align(Alignment.CenterHorizontally))
                    Text(m.title, fontSize = 19.sp, color = af.fg)
                    Text(info.genres.joinToString(" • "), color = af.ac, fontSize = 13.sp)
                    Text(info.desc, color = af.tx2, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val start = last?.chapter ?: chapters.lastOrNull()?.slug
                        if (start != null) Button({ go(read(slug, start)) }) { Text(if (last != null) "متابعة القراءة" else "ابدأ القراءة") }
                        FilledTonalButton({ scope.launch { store.update { d -> d.copy(fav = if (fav) d.fav.filter { it.slug != slug } else listOf(m) + d.fav) } } }) {
                            Text(if (fav) "إزالة من المفضلة" else "إضافة للمفضلة")
                        }
                    }
                }
                SectionHeader("الفصول (${chapters.size})")
            }
            items(chapters, key = { it.slug }) { c ->
                Text(c.name, Modifier.fillMaxWidth().clickable { go(read(slug, c.slug)) }.padding(16.dp, 14.dp),
                    color = if ("$slug/${c.slug}" in data.pos) af.mu else af.fg)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MangaReaderScreen(vm: AppViewModel, slug: String, chapter: String, replace: (String) -> Unit, onTitle: (String) -> Unit) {
    val ctx = LocalContext.current
    val src = remember { MangaSource(vm.repo.client) }
    val store = remember { MangaStore(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    val (st, retry) = loading(slug, chapter) {
        val pages = src.pages(slug, chapter)
        if (pages.isEmpty()) error("no pages")
        val chapters = src.chapters(slug)
        Triple(pages, chapters, src.info(slug).first.item) to store.snapshot()
    }
    LoadBox(st, retry) { (content, saved) ->
        val (pages, chapters, manga) = content
        val index = chapters.indexOfFirst { it.slug == chapter }
        val name = chapters.getOrNull(index)?.name ?: chapter
        SideEffect { onTitle(name) }
        var horizontal by remember { mutableStateOf(saved.horizontal) }
        val start = (saved.pos["$slug/$chapter"] ?: 0).coerceIn(0, pages.lastIndex)
        var current by remember { mutableIntStateOf(start) }
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        val zoom = rememberTransformableState { z, pan, _ ->
            scale = (scale * z).coerceIn(1f, 4f)
            offset = if (scale == 1f) Offset.Zero else offset + pan
        }
        LaunchedEffect(current) {
            store.update { d ->
                val item = manga.copy(chapter = chapter, chapterName = name)
                d.copy(pos = d.pos + ("$slug/$chapter" to current), hist = (listOf(item) + d.hist.filter { it.slug != slug }).take(60))
            }
        }
        val image: @Composable (String, Modifier) -> Unit = { url, mod ->
            var attempt by remember { mutableIntStateOf(0) }
            key(attempt) {
                SubcomposeAsyncImage(
                    model = ImageRequest.Builder(ctx).data(url).addHeader("Referer", "$MANGA_SITE/").addHeader("User-Agent", MANGA_UA).build(),
                    contentDescription = null, modifier = mod, contentScale = if (horizontal) ContentScale.Fit else ContentScale.FillWidth,
                    loading = { Box(Modifier.fillMaxWidth().height(300.dp), Alignment.Center) { CircularProgressIndicator() } },
                    error = { ErrorBox { attempt++ } },
                )
            }
        }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().transformable(zoom, canPan = { scale > 1f })) {
                val layer = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
                if (horizontal) {
                    val pager = rememberPagerState(current) { pages.size }
                    LaunchedEffect(pager.currentPage) { current = pager.currentPage; scale = 1f; offset = Offset.Zero }
                    HorizontalPager(pager, layer, userScrollEnabled = scale == 1f) { image(pages[it], Modifier.fillMaxSize()) }
                } else {
                    val list = rememberLazyListState(current)
                    LaunchedEffect(list.firstVisibleItemIndex) { current = list.firstVisibleItemIndex }
                    LazyColumn(layer, list) { items(pages) { image(it, Modifier.fillMaxWidth()) } }
                }
            }
            // chapters are newest first
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton({ replace(read(slug, chapters[index + 1].slug)) }, enabled = index >= 0 && index < chapters.lastIndex) { Text("السابق") }
                TextButton({ horizontal = !horizontal; scale = 1f; offset = Offset.Zero; scope.launch { store.update { it.copy(horizontal = horizontal) } } }) {
                    Text("${current + 1}/${pages.size} • " + if (horizontal) "أفقي" else "رأسي")
                }
                TextButton({ replace(read(slug, chapters[index - 1].slug)) }, enabled = index > 0) { Text("التالي") }
            }
        }
    }
}
