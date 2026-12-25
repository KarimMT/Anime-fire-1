package com.animefire.km.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import com.animefire.km.data.LocalDownloads
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animefire.km.data.*
import com.animefire.km.domain.toCard
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load

@Composable
private fun StoppedBox(onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
            Text("هذا السيرفر متوقف حالياً", color = Color.White, textAlign = TextAlign.Center, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onRetry) { Text("إعادة المحاولة") }
        }
    }
}

private class WatchData(val a: Content, val el: List<Episode>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WatchScreen(vm: AppViewModel, type: String, cid: String, eid: String, go: (String) -> Unit, replace: (String) -> Unit, onTitle: (String) -> Unit) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    val mv = type == "movie"
    val user by vm.user.collectAsState()
    val fs by vm.fullscreen.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val state by produceState<Load<WatchData>>(Load.Loading, cid, tick) {
        value = try {
            val a = vm.repo.find(cid, mv)
            if (a == null) Load.Fail else Load.Ok(WatchData(a, if (mv) listOf(movieEpisode(a)) else vm.repo.episodes(cid)))
        } catch (e: Exception) { Load.Fail }
    }
    BackHandler(fs) { vm.fullscreen.value = false }
    FullscreenEffect(fs)
    DisposableEffect(Unit) { onDispose { vm.fullscreen.value = false } }
    var dl by remember { mutableStateOf<Pair<Content, Episode>?>(null) }

    LoadBox(state, { tick++ }) { d ->
        val a = d.a
        val idx = d.el.indexOfFirst { it.id == eid }.let { if (it < 0) 0 else it }
        val ep = d.el.getOrNull(idx)
        if (ep == null) { EmptyBox("الحلقة غير متوفرة"); return@LoadBox }
        val prev = d.el.getOrNull(idx - 1)
        val next = d.el.getOrNull(idx + 1)
        val title = a.titleAr + if (ep.number > 0) " — حلقة ${ep.number}" else ""
        LaunchedEffect(title) { onTitle(title) }
        LaunchedEffect(cid, eid) {
            vm.pushHistory(a.toCard().copy(badge = if (ep.number > 0) "حلقة ${ep.number}" else "", epId = ep.id, epNum = ep.number))
            vm.markWatched(cid, ep.id)
        }
        val s0 = ep.sources
        val localSrc = remember(cid, ep.id) {
            LocalDownloads.localFile(ctx, cid + "|" + ep.id)?.let {
                com.animefire.km.data.Source("محمّل (بدون إنترنت)", android.net.Uri.fromFile(it).toString(), "direct", "", false)
            }
        }
        val names = remember(a) {
            buildList {
                add(a.titleEn); add(a.titleJa); add(a.titleAr)
                addAll(vm.repo.a3.altNames[a.id].orEmpty())   // every alternative name, so a romaji/English title matches
            }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
        val found by produceState<com.animefire.km.data.SiteSources.Found?>(null, cid, ep.id) {
            value = com.animefire.km.data.SiteSources.find(names, if (mv) 0 else ep.number)
        }
        val base = listOfNotNull(localSrc) +
            (s0 + ep.downloads.filter { safeUrl(it.url).isNotEmpty() && srcKind(it) in listOf("video", "hls", "dash") && s0.none { x -> x.url == it.url } })
                .sortedByDescending { qualityRank(it) }  // best quality first (stable: equal quality keeps the admin's order)
        // site results are appended after the existing servers so the selected index never shifts;
        // best quality first, and servers that play in-app before the ones that only open in a browser
        val site = found?.sources.orEmpty().sortedByDescending { qualityRank(it) }
        val servers = (base + site.sortedBy { if (it.type == "external") 1 else 0 }).distinctBy { it.url }
        val route = { e: Episode -> if (mv) "watch/movie/$cid/m" else "watch/anime/$cid/${e.id}" }

        var cur by remember(cid, eid) { mutableStateOf((user.server[cid + eid] ?: 0).coerceIn(0, (servers.size - 1).coerceAtLeast(0))) }
        var lastPos by remember(cid, eid) { mutableLongStateOf(0L) }
        // servers that stopped working are remembered, and the next playable one is picked automatically
        var dead by remember(cid, eid) { mutableStateOf(emptySet<Int>()) }
        var retry by remember(cid, eid) { mutableIntStateOf(0) }
        LaunchedEffect(cur, dead, servers.size) {
            if (cur in dead) ((cur + 1 until servers.size) + (0 until cur))
                .firstOrNull { it !in dead && srcKind(servers[it]) != "external" }?.let { cur = it }
        }
        val retryAll: () -> Unit = {
            servers.forEach { com.animefire.km.data.Extractors.invalidate(it.url) }
            dead = emptySet(); retry++
        }
        val s = servers.getOrNull(cur)
        val kind = if (s == null) "none" else if (cur in dead) "stopped" else srcKind(s)
        // anime3rb page: the qualities it offers (null = still loading); the chosen one is kept per server
        val isA3 = s != null && com.animefire.km.data.Extractors.isAnime3rb(s.url)
        val quals by produceState<List<Extractors.Quality>?>(null, s?.url, retry) {
            value = null
            value = if (isA3) Extractors.onePerHeight(Extractors.qualities(s!!.url)) else emptyList()
        }
        var qKey by remember(cid, eid, cur) { mutableStateOf<String?>(null) }   // null = default / last choice
        var alt by remember(cid, eid, cur, qKey) { mutableIntStateOf(0) }        // next alternative link after a failure
        val qSel = quals?.let { l -> l.firstOrNull { it.key == qKey } ?: Extractors.pickQuality(l) }
        val startMs = remember(cid, eid, cur, qSel?.key) { if (lastPos > 5000) lastPos else (user.pos[cid + eid] ?: 0L) }

        Column(Modifier.fillMaxSize().background(if (fs) Color.Black else Color.Transparent)) {
            Box(if (fs) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                when (kind) {
                    "none" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("لا توجد سيرفرات لهذه الحلقة", color = Color.White) }
                    "stopped" -> StoppedBox(retryAll)
                    "external" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Poster(a.backdrop.ifEmpty { a.poster }, a.id, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Color(0xAA000000)))
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                            Text("هذا السيرفر يعمل داخل صفحة ويب ولا يدعم المشغّل الأصلي", color = Color.White, textAlign = TextAlign.Center, fontSize = 13.sp)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { openExternal(ctx, s!!.url) }) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("فتح السيرفر") }
                        }
                    }
                    else -> key(s!!.url, retry) {
                    val srcUrl = s.url
                    val resolved by produceState<String?>(if (com.animefire.km.data.Extractors.isPage(srcUrl)) null else srcUrl, srcUrl, qSel?.key, quals, alt) {
                        value = if (isA3) { if (quals == null) null else qSel?.let { q -> (listOf(q.url) + q.alternates).let { it[alt.coerceAtMost(it.lastIndex)] } } ?: "" } else com.animefire.km.data.Extractors.resolve(srcUrl) ?: ""
                    }
                    when (resolved) {
                    null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
                    "" -> {
                        LaunchedEffect(Unit) { dead = dead + cur }
                        StoppedBox(retryAll)
                    }
                    else -> NativePlayer(
                        url = resolved!!, subtitle = ep.subtitle, subLabel = ep.subtitleLabel, title = title, startMs = startMs,
                        speed = user.speed, ccOn = user.cc, hasNext = next != null, fullscreen = fs, modifier = Modifier.fillMaxSize(),
                        onToggleFullscreen = { vm.fullscreen.value = !fs }, onSpeed = { vm.setSpeed(it) }, onCc = { vm.setCc(it) },
                        onProgress = { p, dur ->
                            if (p > 0) { lastPos = p; vm.savePosition(cid, ep.id, p, if (dur > 0) minOf(1f, p / dur.toFloat()) else null) }
                        },
                        onEnded = {
                            vm.savePosition(cid, ep.id, 0, 1f)
                            if (user.autoplay && next != null && !mv) replace(route(next))
                        },
                        onNext = { if (next != null) replace(route(next)) },
                        onFail = {
                            com.animefire.km.data.Extractors.invalidate(srcUrl)
                            if (alt < (qSel?.alternates?.size ?: 0)) alt++ else dead = dead + cur
                        },
                        srcQualities = quals.orEmpty().map { it.label to "" },
                        srcQualityCur = quals.orEmpty().indexOfFirst { it.key == qSel?.key },
                        onSrcQuality = { i -> quals?.getOrNull(i)?.let { qKey = it.key; Extractors.preferredQuality = it.key } },
                    )
                    }
                    }
                }
            }
            if (!fs) LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(title, fontSize = 17.sp) }
                item {
                    val f = found
                    val msg = when {
                        f == null -> null
                        f.failed.isNotEmpty() -> "تعذّر الاتصال ببعض المصادر"
                        f.sources.isEmpty() -> "لا توجد نتائج مطابقة"
                        else -> null
                    }
                    if (msg != null) Text(msg, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
                if (servers.isNotEmpty()) item {
                    Column {
                        Text("السيرفرات", modifier = Modifier.padding(bottom = 8.dp))
                        servers.withIndex().chunked(2).forEach { row ->
                            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { (j, sv) ->
                                    ServerCard(j, sv, selected = j == cur, modifier = Modifier.weight(1f)) { dead = dead - j; cur = j; vm.setServer(cid, ep.id, j) }
                                }
                                if (row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (isA3 && quals.orEmpty().size > 1) item {
                    Column {
                        Text("الجودة", modifier = Modifier.padding(bottom = 8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            quals.orEmpty().forEach { q ->
                                val on = q.key == qSel?.key
                                Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) af.ac else af.s2), contentAlignment = Alignment.Center) {
                                    TextButton(onClick = { qKey = q.key; Extractors.preferredQuality = q.key }) {
                                        Text(q.label, color = if (on) af.bg else af.fg, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!mv) item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(user.autoplay, { vm.setAutoplay(it) }); Spacer(Modifier.width(8.dp)); Text("تشغيل تلقائي")
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (prev != null) FilledTonalButton(onClick = { replace(route(prev)) }, Modifier.weight(1f)) { Text("السابقة") }
                        if (next != null) Button(onClick = { replace(route(next)) }, Modifier.weight(1f)) { Text("التالية") }
                        FilledTonalButton(onClick = { dl = a to ep }, Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("تحميل")
                        }
                    }
                }
                if (d.el.size > 1) item {
                    Column {
                        Text("الحلقات", modifier = Modifier.padding(bottom = 8.dp))
                        val wd = (user.watched[cid].orEmpty()).toSet()
                        val eps = d.el.filter { it.season == ep.season }
                        val cols = 2
                        val shape = RoundedCornerShape(16.dp)
                        eps.chunked(cols).forEach { rowEps ->
                            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowEps.forEach { e ->
                                    val cur = e.id == ep.id
                                    val label = if (e.number > 0) "${e.number}" else "•"
                                    val title = e.title.ifBlank { if (e.number > 0) "الحلقة ${e.number}" else "حلقة" }
                                    Row(
                                        Modifier.weight(1f).height(72.dp).clip(shape)
                                            .background(if (cur) af.ac else if (e.id in wd) af.sk else af.s2)
                                            .border(1.dp, if (cur) af.ac else af.line, shape)
                                            .clickable { if (!cur) replace(route(e)) },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            Modifier.width(56.dp).fillMaxHeight()
                                                .background(if (cur) Color.Black.copy(alpha = 0.12f) else af.ac.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                label, color = if (cur) af.bg else af.ac,
                                                textDecoration = TextDecoration.Underline, fontSize = 20.sp,
                                            )
                                        }
                                        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center) {
                                            Text(
                                                title, color = if (cur) af.bg else af.fg,
                                                fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 18.sp,
                                            )
                                            if (e.filler) Text("حلقة حشو", color = if (cur) af.bg else af.pk, fontSize = 11.sp)
                                        }
                                    }
                                }
                                repeat(cols - rowEps.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
    dl?.let { (a, e) -> DownloadSheet(vm, a, e) { dl = null } }
}
