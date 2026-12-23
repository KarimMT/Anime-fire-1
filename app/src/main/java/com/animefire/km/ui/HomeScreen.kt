package com.animefire.km.ui

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.tween
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.animefire.km.data.Banner
import com.animefire.km.data.MediaCard
import com.animefire.km.data.Section
import com.animefire.km.domain.toCard
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load
import kotlinx.coroutines.delay

data class HomeData(val sections: List<Section>, val banners: List<Banner>)

fun bannerRoute(b: Banner): String {
    val t = b.target.substringBefore(':', ""); val id = b.target.substringAfter(':', "")
    return if (id.isEmpty()) "home" else "detail/${if (t == "m") "movie" else "anime"}/$id"
}

fun moreRoute(s: Section): String = when (s.kind) {
    "manual" -> "list/section/${s.id}"
    "new_episodes" -> "list/new/x"
    "continue" -> "history"
    else -> "list/${s.kind}/${s.filter.ifEmpty { "anime" }}"
}

// "al-" cards come from AniList and are looked up on anime3rb first
fun cardRoute(c: MediaCard) = if (c.id.startsWith("al-")) "al/${c.id}" else "detail/${c.kind}/${c.id}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, go: (String) -> Unit, header: @Composable (solid: Boolean) -> Unit, epMenu: (MediaCard) -> Unit) {
    val af = LocalAf.current
    val user by vm.user.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val state by produceState<Load<HomeData>>(Load.Loading, tick) {
        if (tick > 0) vm.repo.invalidate()
        value = try {
            val secs = vm.repo.sections().filter { it.visible }.sortedBy { it.order }
            val bn = vm.uc.banners()
            val auto = runCatching { vm.repo.settings().bannerAuto }.getOrDefault(false)
            // newest titles only when the admin enabled it, or has no banners at all
            val nw = if (!auto && bn.isNotEmpty()) emptyList() else runCatching {
                vm.repo.animes().filter { it.backdrop.isNotEmpty() || it.poster.isNotEmpty() }
                    .sortedByDescending { it.created }.take(6)
            }.getOrDefault(emptyList())
            val used = bn.map { it.target }.toSet()
            val all = bn + nw.filter { "a:${it.id}" !in used }
                .map { Banner(it.titleAr, it.backdrop.ifEmpty { it.poster }, "a:${it.id}", 0, true, fresh = true) }
            Load.Ok(HomeData(secs, all))
        } catch (e: Exception) { Load.Fail }
        refreshing = false
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 40 } }
    val hasBanner = (state as? Load.Ok<HomeData>)?.v?.banners?.isNotEmpty() == true
    Box(Modifier.fillMaxSize()) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { refreshing = true; tick++ }, modifier = Modifier.fillMaxSize()) {
        LoadBox(state, { tick++ }) { d ->
            val seen = HashSet<String>()
            val cont = user.hist.filter { it.epId.isNotEmpty() && seen.add(it.id) }.take(12)
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    if (d.banners.isNotEmpty()) BannerPager(d.banners, go)
                    else Spacer(Modifier.statusBarsPadding().height(56.dp))
                }
                item { QuickAccess(go) }
                if (cont.isNotEmpty()) item {
                  Column {
                    SectionHeader("أكمل المشاهدة") { go("history") }
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(cont, key = { it.id }) { c ->
                            ContinueCard(c, vm.progress(user, c.id, c.epId), { go("watch/${c.kind}/${c.id}/${c.epId}") }, width = 320.dp)
                        }
                    }
                  }
                }
                val own = d.sections.filter { it.kind != "continue" }
                // the best anime are always shown; the other defaults only until the admin adds sections
                val best = Section("def_top", "أفضل الأنميات", "top_rated", "anime", 15, "", 0, true)
                val secs = when {
                    own.isEmpty() -> listOf(
                        best,
                        Section("def_new", "حلقات جديدة", "new_episodes", "anime", 0, "", 1, true),
                        Section("def_on", "أفضل الأنميات المستمرة", "top_rated", "ongoing", 15, "", 2, true),
                        Section("def_mv", "أفضل الأفلام", "top_rated", "movies", 15, "", 3, true),
                    )
                    own.none { it.kind == "top_rated" } -> listOf(best) + own
                    else -> own
                }
                items(secs, key = { it.id }) { s ->
                  Column {
                    SectionHeader(s.title) { go(moreRoute(s)) }
                    val cards by produceState<Load<List<MediaCard>>>(Load.Loading, s.id, tick) {
                        value = try { Load.Ok(vm.uc.sectionItems(s)) } catch (e: Exception) { Load.Fail }
                    }
                    when (val l = cards) {
                        Load.Loading -> Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            repeat(3) { SkeletonBox(Modifier.width(112.dp).height(168.dp)) }
                        }
                        Load.Fail -> EmptyBox("تعذّر التحميل")
                        is Load.Ok -> AnimeRow(l.v, compact = listOf("view", "popular", "top").any { it in s.kind }) { c -> if (c.epId.isNotEmpty()) epMenu(c) else go(cardRoute(c)) }
                    }
                  }
                }
                item {
                    // local recommendations: genres of recently watched titles, excluding those already watched
                    val picks by produceState(emptyList<MediaCard>(), user.hist, tick) {
                        value = runCatching {
                            val all = vm.repo.animes()
                            val watched = user.hist.map { it.id }.toSet()
                            val liked = all.filter { it.id in watched }.flatMap { it.genreList }.toSet()
                            all.filter { a -> a.id !in watched && a.genreList.any { it in liked } }
                                .sortedByDescending { a -> a.genreList.count { it in liked } * 10 + a.rating }
                                .take(15).map { it.toCard() }
                        }.getOrDefault(emptyList())
                    }
                    if (picks.isNotEmpty()) Column {
                        SectionHeader("أنميات مقترحة لك")
                        AnimeRow(picks, compact = false) { go(cardRoute(it)) }
                    }
                }
            }
        }
    }
    header(scrolled || !hasBanner)
    }
}

@Composable
private fun QuickAccess(go: (String) -> Unit) {
    val af = LocalAf.current
    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(af.bg2.copy(alpha = .6f))) {
        listOf(
            Triple("متابعة المشاهدة", Icons.Rounded.PlayCircle, "history"), Triple("التنزيلات", Icons.Rounded.Download, "downloads"),
            Triple("السجل", Icons.Rounded.History, "history"), Triple("المفضلة", Icons.Rounded.Star, "favs"),
        ).forEach { (label, icon, route) ->
            Column(Modifier.weight(1f).clickable { go(route) }.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = af.ac)
                Text(label, fontSize = 11.sp, color = af.ac, maxLines = 1)
            }
        }
    }
}

@Composable
private fun AnimeRow(cards: List<MediaCard>, compact: Boolean, onClick: (MediaCard) -> Unit) {
    if (cards.isEmpty()) { EmptyBox("لا يوجد محتوى بعد"); return }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(cards, key = { it.id + it.epId }) { c ->
            Box(Modifier.width(if (compact) 96.dp else 112.dp).aspectRatio(if (compact) 4f / 5f else 2f / 3f)
                .clip(RoundedCornerShape(12.dp)).clickable { onClick(c) }) {
                Poster(rememberMeta(c.title).coverOr(c.poster), c.id, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.55f to Color.Transparent, 1f to Color(0xEE0C0910))))
                if (c.badge.isNotEmpty()) Text(c.badge, color = Color.White, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(LocalAf.current.ac).padding(horizontal = 8.dp, vertical = 2.dp))
                Text(c.title, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp))
            }
        }
    }
}

@Composable
fun BannerPager(banners: List<Banner>, go: (String) -> Unit) {
    val af = LocalAf.current
    var index by remember(banners.size) { mutableStateOf(0) }
    LaunchedEffect(index, banners.size) {
        if (banners.size > 1) { delay(4000); index = (index + 1) % banners.size }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3.6f).pointerInput(banners.size) {
        var drag = 0f
        detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
            if (kotlin.math.abs(drag) > 80) index = (index + (if (drag > 0) 1 else banners.size - 1)) % banners.size
        }) { _, x -> drag += x }
    }) {
        Crossfade(index, animationSpec = tween(900), label = "banner") { i ->
            val b = banners.getOrNull(i) ?: return@Crossfade
            Box(Modifier.fillMaxSize().clickable { go(bannerRoute(b)) }) {
                AsyncImage(model = if (b.custom) b.image else rememberMeta(b.title).coverOr(b.image), contentDescription = b.title, contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(0f, -.5f), filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x99000000), .3f to Color.Transparent, .5f to Color.Transparent, 1f to af.bg)))
                if (b.fresh) Row(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(top = 58.dp, start = 14.dp)
                    .clip(CircleShape).background(af.ac).padding(horizontal = 14.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = Color.White); Spacer(Modifier.width(4.dp))
                    Text("جديد", color = Color.White, fontSize = 12.sp, fontFamily = AfFont)
                }
                Column(Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 24.dp)) {
                    Text(b.title, color = Color.White, fontSize = 21.sp, fontFamily = AfFont, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { go(bannerRoute(b)) }, colors = ButtonDefaults.buttonColors(containerColor = af.ac, contentColor = Color.White)) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("مشاهدة", fontFamily = AfFont)
                        }
                        OutlinedButton(onClick = { go(bannerRoute(b)) }, border = BorderStroke(1.dp, af.ac.copy(alpha = .8f)),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0x55000000), contentColor = Color.White)) {
                            Text("التفاصيل", fontFamily = AfFont); Spacer(Modifier.width(8.dp)); Icon(Icons.Rounded.Info, null, Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        if (banners.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(banners.size) { k ->
                val w by animateFloatAsState(if (k == index) 18f else 7f, label = "dot")
                Box(Modifier.height(7.dp).width(w.dp).clip(CircleShape).background(if (k == index) af.ac else Color(0x55FFFFFF)))
            }
        }
    }
}
