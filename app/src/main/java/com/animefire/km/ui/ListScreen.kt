package com.animefire.km.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.animefire.km.data.Content
import com.animefire.km.data.MediaCard
import com.animefire.km.domain.Sorts
import com.animefire.km.domain.toCard
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load

val LIST_TITLES = mapOf(
    "top_rated/anime" to "أفضل الأنميات", "top_rated/ongoing" to "أفضل الأنميات المستمرة",
    "top_rated/completed" to "أفضل الأنميات المنتهية", "top_rated/movies" to "أفضل الأفلام",
    "recent/anime" to "قائمة الأنمي", "season/anime" to "أنميات الموسم", "recent/upcoming" to "قادم قريباً",
    "recent/animation" to "قائمة الأنيميشن", "most_viewed/anime" to "الأكثر مشاهدة", "recent/movies" to "الأفلام",
    "new/x" to "حلقات جديدة",
)

fun listTitle(kind: String, filter: String) = LIST_TITLES["$kind/$filter"] ?: if (kind == "section") "قسم" else "القائمة"

private class ListData(val raw: List<Content>, val cards: List<MediaCard>, val rich: Boolean, val title: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(vm: AppViewModel, kind: String, filter: String, focus: Boolean, onTitle: (String) -> Unit, go: (String) -> Unit, epMenu: (MediaCard) -> Unit) {
    val af = LocalAf.current
    var tick by remember { mutableIntStateOf(0) }
    val data by produceState<Load<ListData>>(Load.Loading, kind, filter, tick) {
        value = try {
            when (kind) {
                "new" -> Load.Ok(ListData(emptyList(), vm.uc.newEpisodes(200), false, ""))
                "section" -> {
                    val s = vm.repo.section(filter)
                    Load.Ok(ListData(emptyList(), if (s != null) vm.uc.sectionItems(s, 100) else emptyList(), false, s?.title ?: "قسم"))
                }
                else -> Load.Ok(ListData(if (kind == "top_rated") vm.uc.top(filter) else vm.uc.pool(filter), emptyList(), true, ""))
            }
        } catch (e: Exception) { Load.Fail }
    }
    LaunchedEffect(data) { (data as? Load.Ok)?.v?.title?.takeIf { it.isNotEmpty() }?.let(onTitle) }

    var q by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable(kind) { mutableStateOf(if (kind in listOf("top_rated", "most_viewed", "season")) kind else "recent") }
    var status by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableStateOf(24) }
    var sheet by remember { mutableStateOf(false) }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(focus, data) { if (focus && data is Load.Ok) runCatching { focusReq.requestFocus() } }

    val found by produceState(emptyList<Content>(), q, filter) {
        value = emptyList()
        if (q.isNotBlank()) {
            kotlinx.coroutines.delay(400)
            value = try { vm.repo.a3.search(q.trim()).filter { it.isMovie == (filter == "movies") } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
        }
    }

    LoadBox(data, { tick++ }) { d ->
        val shown: List<MediaCard> = if (d.rich) {
            val qq = q.trim().lowercase()
            (d.raw + found).distinctBy { it.id }.filter {
                (qq.isEmpty() || found.any { f -> f.id == it.id } || (it.titleAr + " " + it.titleEn).lowercase().contains(qq)) &&
                    (status.isEmpty() || it.status == status) && (year.isEmpty() || it.year == year) &&
                    (genre.isEmpty() || it.genres.contains(genre))
            }.sortedWith(Sorts.comparator(order)).map { it.toCard() }
        } else d.cards
        val activeFilters = listOf(order != "recent" && order != kind, status, year, genre).count { it == true || (it is String && it.isNotEmpty()) }

        LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (d.rich) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        q, { q = it; count = 24 }, Modifier.weight(1f).focusRequester(focusReq), singleLine = true,
                        placeholder = { Text("ابحث عن عمل…") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        shape = RoundedCornerShape(14.dp),
                    )
                    BadgedBox(badge = { if (activeFilters > 0) Badge { Text("$activeFilters") } }) {
                        FilledTonalIconButton(onClick = { sheet = true }) { Icon(Icons.Rounded.Tune, "الفلتر") }
                    }
                }
            }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyBox("لا يوجد محتوى بعد") }
            items(shown.take(count), key = { it.id + it.epId }) { c ->
                PosterCard(c, { if (c.epId.isNotEmpty()) epMenu(c) else go(cardRoute(c)) }, width = 104.dp)
            }
            if (shown.size > count) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    FilledTonalButton(onClick = { count += 24 }) { Text("تحميل المزيد") }
                }
            }
        }

        if (sheet) {
            val genres = remember(d) { d.raw.flatMap { it.genreList }.distinct() }
            ModalBottomSheet(onDismissRequest = { sheet = false }, containerColor = af.nav) {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                    Text("الفلتر", style = MaterialTheme.typography.titleLarge)
                    FilterGroup("الترتيب", listOf("top_rated" to "الأعلى تقييماً", "most_viewed" to "الأكثر مشاهدة", "recent" to "الأحدث إضافة", "season" to "الأحدث موسماً"), order) { order = it; count = 24 }
                    if (filter == "anime") FilterGroup("الحالة", listOf("" to "كل الحالات", "ongoing" to "مستمر", "completed" to "منتهي", "upcoming" to "قادم"), status) { status = it; count = 24 }
                    Text("السنة", Modifier.padding(top = 12.dp, bottom = 4.dp), color = af.mu)
                    OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4); count = 24 }, singleLine = true, placeholder = { Text("مثال: 2026") })
                    FilterGroup("التصنيف", listOf("" to "كل التصنيفات") + genres.map { it to it }, genre) { genre = it; count = 24 }
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { order = if (kind in listOf("top_rated", "most_viewed", "season")) kind else "recent"; status = ""; year = ""; genre = "" }, Modifier.weight(1f)) { Text("إعادة ضبط") }
                        Button(onClick = { sheet = false }, Modifier.weight(1f)) { Text("عرض النتائج") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterGroup(title: String, items: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Text(title, Modifier.padding(top = 12.dp, bottom = 6.dp), color = LocalAf.current.mu)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (v, t) -> Chip(t, selected = v == selected, onClick = { onPick(v) }) }
    }
}

@Composable
fun CatalogScreen(vm: AppViewModel, go: (String) -> Unit) {
    val rows = listOf(
        "top_rated/anime" to "أفضل الأنميات", "top_rated/ongoing" to "أفضل الأنميات المستمرة",
        "top_rated/completed" to "أفضل الأنميات المنتهية", "top_rated/movies" to "أفضل الأفلام",
        "recent/anime" to "أحدث الأنمي", "recent/movies" to "أحدث الأفلام",
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(rows.size) { i ->
            val (r, t) = rows[i]
            val cards by produceState<Load<List<MediaCard>>>(Load.Loading, r) {
                value = try {
                    val (kind, filter) = r.split('/')
                    val l = if (kind == "top_rated") vm.uc.top(filter) else vm.uc.pool(filter)
                    Load.Ok(l.take(15).map { it.toCard() })
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Load.Fail }
            }
            Column {
                SectionHeader(t) { go("list/$r") }
                when (val c = cards) {
                    Load.Loading -> Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        repeat(3) { SkeletonBox(Modifier.width(112.dp).height(168.dp)) }
                    }
                    Load.Fail -> EmptyBox("تعذّر التحميل")
                    is Load.Ok -> PosterRow(c.v) { go(cardRoute(it)) }
                }
            }
        }
    }
}
