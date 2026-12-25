package com.animefire.km.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animefire.km.data.*
import com.animefire.km.domain.SeasonEntry
import com.animefire.km.domain.epCard
import com.animefire.km.domain.toCard
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun normSrc(u: String): String =
    u.replace(Regex("^https?://(www\\.)?dropbox\\.com", RegexOption.IGNORE_CASE), "https://dl.dropboxusercontent.com")
        .replace(Regex("([?&])dl=0\\b"), "$1dl=1")

private val DIRECT = Regex("\\.(mp4|m4v|webm|mkv|mov|avi|mp3|m4a|zip|rar)(\\?|#|$)", RegexOption.IGNORE_CASE)

/**
 * In-app download (pause / resume supported) of a resolved direct link. Anything that is not a real file
 * (an unresolved page, an HLS/DASH playlist) is opened in a browser of the user's choice instead.
 */
fun enqueueDownload(ctx: Context, url: String, title: String, key: String, srcUrl: String): Boolean {
    val u = normSrc(url)
    val safeTitle = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)
    if (u.substringBefore('?').endsWith(".m3u8", true)) {
        DownloadEngine.start(ctx, key, srcUrl, "$safeTitle.hls/index.m3u8", u)
        return true
    }
    if (u.contains(".mpd", true) || (!DIRECT.containsMatchIn(u) && u == srcUrl)) { openInBrowser(ctx, srcUrl); return false }
    val ext = Regex("\\.(\\w{2,4})(\\?|#|$)").find(u.substringBefore('?'))?.groupValues?.get(1)?.takeIf { it.lowercase() in setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "mp3", "m4a", "zip", "rar") } ?: "mp4"
    val name = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80) + "." + ext
    DownloadEngine.start(ctx, key, srcUrl, name, u)
    return true
}

/** Starts the in-app download of a file captured by the in-app browser (cookies / referer are kept for resume). */
fun enqueueCaptured(ctx: Context, cap: CapturedDownload, title: String, key: String, srcUrl: String) {
    val guessed = android.webkit.URLUtil.guessFileName(cap.url, cap.disposition, cap.mime).substringAfterLast('.', "").lowercase()
    val ext = guessed.takeIf { it in setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "mp3", "m4a", "zip", "rar") } ?: "mp4"
    val name = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80) + "." + ext
    DownloadEngine.start(ctx, key, srcUrl, name, cap.url, cap.headers)
}

fun watchRoute(a: Content, e: Episode) =
    if (a.isMovie) "watch/movie/${a.id}/m" else "watch/anime/${a.id}/${e.id}"

fun movieEpisode(a: Content) = Episode("m", 0, 1, "مشاهدة الفيلم", 0, a.sources, a.downloads, "", "")

// ---------------------------------------------------------------- download sheet
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(vm: AppViewModel, a: Content, e: Episode, onDismiss: () -> Unit) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // download links of this episode from the supported sites (Anime4up ...), fetched when the sheet opens
    val siteDl by produceState<List<Source>>(emptyList(), a.id, e.id) {
        val names = buildList {
            add(a.titleEn); add(a.titleJa); add(a.titleAr)
            addAll(vm.repo.a3.altNames[a.id].orEmpty())
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        value = runCatching { SiteSources.find(names, if (a.isMovie) 0 else e.number) }.getOrNull()?.downloads.orEmpty()
    }
    val list = remember(a, e, siteDl) {
        val seen = HashSet<String>()
        (e.downloads + e.sources.filter { it.dl && it.type != "external" } + siteDl)
            .filter { safeUrl(it.url).isNotEmpty() && seen.add(it.url) }
    }
    var busy by remember { mutableStateOf(-1) }
    var pending by remember { mutableStateOf(-1) }   // index of the server waiting for the internal/external choice
    var qList by remember { mutableStateOf<Pair<Int, List<Extractors.Quality>>?>(null) }   // anime3rb: server index + its qualities (quality window)
    var pickedQ by remember { mutableStateOf<Extractors.Quality?>(null) }                  // anime3rb: the quality chosen for the pending download
    val st by vm.settings.collectAsState()
    var adFor by remember { mutableStateOf<Int?>(null) }   // index of the server waiting for the ad prompt
    var web by remember { mutableStateOf<Source?>(null) }   // server opened in the in-app browser (no direct link found)
    val ext = remember { ExternalDownloader.available(ctx) }
    val lastMode = remember { ExternalDownloader.mode(ctx) }

    fun startDownload(i: Int, s: Source, external: Boolean) {
        ExternalDownloader.setMode(ctx, if (external) "ext" else "in")
        busy = i
        scope.launch {
            val q = pickedQ
            val real = q?.url ?: Extractors.resolve(s.url, force = true)
            val ok = real != null && vm.repo.probe(normSrc(real))
            busy = -1
            if (!ok || real == null) {
                // No direct link could be found
                if (external || Mega.isLink(s.url)) {
                    // external: let the user finish in any app they choose (browser, ADM, IDM ...)
                    toast(ctx, if (external) "لم يُعثر على رابط مباشر — اختر التطبيق لفتح الصفحة" else "التحميل الداخلي غير مدعوم لهذا السيرفر — اختر التطبيق")
                    openInBrowser(ctx, s.url)
                    onDismiss()
                } else {
                    // internal: open the page inside the app; the download is caught as soon as the page starts it
                    toast(ctx, "لم يُعثر على رابط مباشر — اضغط زر التحميل في الصفحة")
                    web = s
                }
                return@launch
            }
            val ttl = a.titleAr + (if (e.number > 0) " E${e.number}" else "") + (q?.let { " " + it.label } ?: "")
            if (external) {
                if (ExternalDownloader.send(ctx, normSrc(real), ttl)) toast(ctx, "تم الإرسال إلى مدير التحميل")
                onDismiss()
                return@launch
            }
            val c = a.toCard().copy(badge = if (e.number > 0) "حلقة ${e.number}" else "", epId = e.id, epNum = e.number)
            // anime3rb: the quality is part of the stored source, so a paused download resumes from the same file
            if (enqueueDownload(ctx, real, ttl, a.id + "|" + e.id, if (q != null) Extractors.withQuality(s.url, q) else s.url)) {
                toast(ctx, "بدأ التحميل — الإيقاف المؤقت من تحميلاتي")
                vm.pushDownload(c)
            }
            onDismiss()
        }
    }

    // ---- in-app browser: shown when the internal download found no direct link
    web?.let { s ->
        InAppBrowserDialog(
            startUrl = s.url,
            onClose = { web = null },
            onCaptured = { cap ->
                web = null
                val ttl = a.titleAr + if (e.number > 0) " E${e.number}" else ""
                enqueueCaptured(ctx, cap, ttl, a.id + "|" + e.id, s.url)
                vm.pushDownload(a.toCard().copy(badge = if (e.number > 0) "حلقة ${e.number}" else "", epId = e.id, epNum = e.number))
                toast(ctx, "بدأ التحميل — يظهر في تحميلاتي")
                onDismiss()
            },
        )
    }

    // anime3rb pages offer several qualities: fetch them and let the user choose before the internal/external choice
    fun begin(i: Int, s: Source) {
        pickedQ = null
        if (!Extractors.isAnime3rb(s.url)) { pending = i; return }
        busy = i
        scope.launch {
            val qs = Extractors.onePerHeight(Extractors.qualities(s.url, force = true))
            busy = -1
            when {
                qs.size > 1 -> qList = i to qs
                qs.size == 1 -> { pickedQ = qs[0]; pending = i }
                else -> pending = i   // no link found: the usual flow (in-app browser / external)
            }
        }
    }

    // ---- ad prompt: same gate as watching (1st, 6th, 11th… new episode), then the download flow continues
    adFor?.let { i ->
        AdGate(st, "download", a.id + "/" + e.id) {
            LaunchedEffect(Unit) {
                adFor = null
                list.getOrNull(i)?.let { begin(i, it) }
            }
        }
    }

    // ---- quality window (anime3rb)
    qList?.let { (idx, qs) ->
        AlertDialog(
            onDismissRequest = { qList = null },
            containerColor = af.nav,
            title = { Text("اختر الجودة") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    qs.forEach { q ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(af.s2)
                                .clickable { qList = null; pickedQ = q; pending = idx }.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Download, null)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(q.label)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { qList = null }) { Text("إلغاء") } },
        )
    }

    // ---- choice window: shown after pressing "تحميل" on a server
    if (pending in list.indices) {
        val s = list[pending]
        val idx = pending
        AlertDialog(
            onDismissRequest = { pending = -1 },
            containerColor = af.nav,
            title = { Text("اختر طريقة التحميل") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        pickedQ?.label ?: downloadLabel(s, idx),
                        color = af.mu, fontSize = 13.sp,
                    )
                    // internal
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(af.s2)
                            .clickable { pending = -1; startDownload(idx, s, false) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Download, null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("تحميل داخلي" + if (lastMode == "in") "  ✓" else "")
                            Text("داخل التطبيق مع إيقاف مؤقت واستئناف من «تحميلاتي»، وإن لم يوجد رابط مباشر تُفتح الصفحة داخل التطبيق", color = af.mu, fontSize = 12.sp)
                        }
                    }
                    // external
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(af.s2)
                            .clickable { pending = -1; startDownload(idx, s, true) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Share, null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("تحميل خارجي (ADM / IDM)" + if (lastMode == "ext") "  ✓" else "")
                            Text(
                                if (ext.isEmpty()) "لم يتم العثور على مدير تحميل، سيظهر لك اختيار التطبيق"
                                else "سيُرسل الرابط إلى " + ext.first(),
                                color = af.mu, fontSize = 12.sp,
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pending = -1 }) { Text("إلغاء") } },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = af.nav) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("التحميل", style = MaterialTheme.typography.titleLarge)
            Text(a.titleAr + if (e.number > 0) " — حلقة ${e.number}" else "", color = af.mu, modifier = Modifier.padding(bottom = 10.dp))
            if (list.isEmpty()) EmptyBox("لا توجد روابط تحميل لهذه الحلقة")
            list.forEachIndexed { i, s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(af.s2).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(downloadLabel(s, i), Modifier.weight(1f))
                    if (busy == i) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else
                        FilledTonalButton(enabled = busy < 0, onClick = { adFor = i }) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("تحميل")
                        }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- episode action sheet (from home cards)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeSheet(vm: AppViewModel, card: MediaCard, go: (String) -> Unit, onDismiss: () -> Unit) {
    val af = LocalAf.current
    var dl by remember { mutableStateOf<Pair<Content, Episode>?>(null) }
    val state by produceState<Load<Pair<Content, Episode>>>(Load.Loading, card) {
        value = try {
            val a = vm.repo.find(card.id, false)
            val e = vm.repo.episodes(card.id).find { it.id == card.epId }
            if (a != null && e != null) Load.Ok(a to e) else Load.Fail
        } catch (x: Exception) { Load.Fail }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = af.nav) {
        Column(Modifier.padding(16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Poster(card.poster, card.id, Modifier.size(width = 60.dp, height = 88.dp).clip(RoundedCornerShape(10.dp)))
                Column { Text(card.title); Text("الحلقة ${card.epNum}", color = af.mu) }
            }
            Button(onClick = { onDismiss(); go("watch/anime/${card.id}/${card.epId}") }, Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("مشاهدة")
            }
            FilledTonalButton(onClick = { (state as? Load.Ok)?.let { dl = it.v } }, Modifier.fillMaxWidth(), enabled = state is Load.Ok) {
                Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(6.dp)); Text("تحميل")
            }
            OutlinedButton(onClick = { onDismiss(); go("detail/anime/${card.id}") }, Modifier.fillMaxWidth()) { Text("تفاصيل الأنمي") }
        }
    }
    dl?.let { (a, e) -> DownloadSheet(vm, a, e) { dl = null; onDismiss() } }
}

// ---------------------------------------------------------------- details
private class DetailData(val a: Content, val el: List<Episode>, val all: List<Content>)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(vm: AppViewModel, type: String, id: String, go: (String) -> Unit, onTitle: (String) -> Unit) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    val mv = type == "movie"
    val user by vm.user.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val state by produceState<Load<DetailData>>(Load.Loading, type, id, tick) {
        value = try {
            val all = if (mv) vm.repo.movies() else vm.repo.animes()
            val a = vm.repo.find(id, mv)
            if (a == null) Load.Fail else Load.Ok(DetailData(a, if (mv) emptyList() else vm.repo.episodes(id), all))
        } catch (e: Exception) { Load.Fail }
    }
    var seasonsSheet by remember { mutableStateOf(false) }
    LoadBox(state, { tick++ }) { d ->
        val a = d.a
        val last = if (mv) null else user.hist.find { it.id == id && it.epId.isNotEmpty() }
        val sn = if (mv) emptyList() else vm.uc.seasonsOf(a, d.el)
        val grp = if (mv) emptyList() else vm.uc.groupOf(a, d.all)
        val nt = if (mv) 0L else vm.uc.nextAir(a)
        val fav = vm.isFav(user, id)
        val sim = remember(a, d.all) {
            val gs = a.genreList
            d.all.filter { it.id != id }.map { x -> x to x.genreList.count { it in gs } }.filter { it.second > 0 }
                .sortedWith(compareByDescending<Pair<Content, Int>> { it.second }.thenByDescending { it.first.rating }).take(10).map { it.first }
        }
        LaunchedEffect(id) { vm.bump(if (mv) "movies" else "anime", id); onTitle(a.titleAr) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                Box(Modifier.fillMaxWidth().height(210.dp)) {
                    Poster(rememberMeta(a.titleAr).coverOr(a.backdrop.ifEmpty { a.poster }), a.id, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x33000000), af.bg))))
                }
            }
            item {
                Row(Modifier.padding(horizontal = 16.dp).offset(y = (-60).dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Bottom) {
                    Poster(rememberMeta(a.titleAr).coverOr(a.poster), a.id, Modifier.size(width = 112.dp, height = 168.dp).clip(RoundedCornerShape(14.dp)))
                    Column(Modifier.padding(bottom = 6.dp)) {
                        Text(a.titleAr, fontSize = 20.sp)
                        if (a.titleEn.isNotEmpty() || a.titleJa.isNotEmpty()) Text(a.titleEn.ifEmpty { a.titleJa }, color = af.mu, fontSize = 13.sp)
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp).offset(y = (-48).dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val sl = listOf(SEASON_NAME[a.seasonName] ?: "", if (a.seasonYear > 0) a.seasonYear.toString() else a.year).filter { it.isNotEmpty() }.joinToString(" ")
                    val st1 = listOfNotNull(
                        if (mv) null else STATUS[rememberMeta(a.titleAr)?.status ?: a.status], sl.ifEmpty { null },
                    ).joinToString(" • ")
                    val st2 = listOf(a.age, if (mv) "فيلم" else FORMAT[a.format] ?: "").filter { it.isNotEmpty() }.joinToString(" • ")
                    if (st1.isNotEmpty()) Text(st1, color = af.tx2)
                    if (st2.isNotEmpty()) Text(st2, color = af.mu, fontSize = 13.sp)
                    if (nt > 0) Countdown(nt)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { go(if (mv) "mv/$id" else "eps/$id?s=0") }, Modifier.weight(1f).height(48.dp)) {
                            Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("المشاهدة والتحميل")
                        }
                        if ((rememberMeta(a.titleAr)?.score ?: a.rating) > 0) Row(Modifier.clip(RoundedCornerShape(14.dp)).background(af.s2).padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Star, null, tint = Color(0xFFFFC857), modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(fmtRating(rememberMeta(a.titleAr)?.score ?: a.rating))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = {
                            val added = vm.toggleFav(a.toCard()); toast(ctx, if (added) "أُضيف إلى المفضلة" else "أُزيل من المفضلة")
                        }, Modifier.weight(1f)) {
                            Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                            Text(if (fav) "في المفضلة" else "أضف للمفضلة", fontSize = 13.sp)
                        }
                        if (grp.isNotEmpty() || sn.size > 1) FilledTonalButton(onClick = { seasonsSheet = true }, Modifier.weight(1f)) {
                            Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("المواسم", fontSize = 13.sp)
                        }
                        if (last != null) FilledTonalButton(onClick = { go("watch/anime/$id/${last.epId}") }, Modifier.weight(1f)) {
                            Text("متابعة المشاهدة", fontSize = 13.sp)
                        }
                    }
                    if (a.desc.isNotEmpty()) Text(a.desc, color = af.tx2, lineHeight = 22.sp)
                    if (a.genreList.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { a.genreList.forEach { Chip(it) } }
                    val rows = listOf(
                        "المصدر" to a.source, "مدة الفيلم" to if (mv && a.duration.isNotEmpty()) a.duration + " دقيقة" else "",
                        "مدة الحلقة" to if (a.epDuration.isNotEmpty()) a.epDuration + " دقيقة" else "", "عرض من" to a.airedFrom,
                        "الي" to if (a.airedFrom.isNotEmpty() || a.airedTo.isNotEmpty()) a.airedTo.ifEmpty { if (a.status == "ongoing") "?" else "" } else "",
                        "عدد الحلقات" to a.eps, "عدد المواسم" to a.seasons, "الاستوديو" to a.studio,
                        "العنوان الانجليزي" to a.titleEn, "العنوان الياباني" to a.titleJa,
                    ).filter { it.second.isNotEmpty() }
                    rows.forEach { (l, v) -> Row { Text("$l : ", color = af.mu, fontSize = 13.sp); Text(v, fontSize = 13.sp) } }
                    if (safeUrl(a.trailer).isNotEmpty()) OutlinedButton(onClick = { openExternal(ctx, a.trailer) }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("العرض الدعائي")
                    }
                }
            }
            if (sn.size > 1) item {
                Column(Modifier.offset(y = (-36).dp)) {
                    SectionHeader("المواسم")
                    FlowRow(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        sn.forEach { s -> Chip(s.title, onClick = { go("eps/$id?s=${s.n}") }) }
                    }
                }
            }
            if (sim.isNotEmpty()) item {
                Column(Modifier.offset(y = (-24).dp)) {
                    SectionHeader(if (mv) "أفلام مشابهة" else "أنميات مشابهة")
                    PosterRow(sim.map { it.toCard() }) { go(cardRoute(it)) }
                }
            }
        }
        if (seasonsSheet) SeasonsSheet(a, grp, sn, toEps = false, go = go) { seasonsSheet = false }
    }
}

@Composable
private fun Countdown(target: Long) {
    val af = LocalAf.current
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(1000); value = System.currentTimeMillis() } }
    val diff = (target - now).coerceAtLeast(0) / 1000
    val parts = listOf(diff / 86400 to "يوم", diff % 86400 / 3600 to "ساعة", diff % 3600 / 60 to "دقيقة", diff % 60 to "ثانية")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(af.s2).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("حلقة جديدة بعد (وقت تقريبي) :", color = af.mu, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            parts.forEach { (v, l) -> Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("$v", fontSize = 20.sp, color = af.ac); Text(l, fontSize = 11.sp, color = af.mu) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeasonsSheet(a: Content, grp: List<Content>, sn: List<SeasonEntry>, toEps: Boolean, go: (String) -> Unit, onDismiss: () -> Unit) {
    val af = LocalAf.current
    val rows = mutableListOf<Pair<String, String>>()
    (if (grp.isEmpty()) listOf(a) else grp).forEach { m ->
        if (m.id == a.id && sn.size > 1) sn.forEach { x -> rows.add((if (m.seasonTitle.isNotEmpty()) m.seasonTitle + " — " else "") + x.title to "eps/${a.id}?s=${x.n}") }
        else rows.add(m.seasonTitle.ifEmpty { m.titleAr } to (if (toEps) "eps/${m.id}?s=0" else "detail/anime/${m.id}"))
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = af.nav) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("المواسم", style = MaterialTheme.typography.titleLarge) }
            items(rows) { (t, r) ->
                Text(t, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(af.s2).clickable { onDismiss(); go(r) }.padding(14.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- episodes / movie watch page
@Composable
fun EpisodesScreen(vm: AppViewModel, id: String, seasonArg: Int, movie: Boolean, go: (String) -> Unit, onTitle: (String) -> Unit) {
    val af = LocalAf.current
    val user by vm.user.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val state by produceState<Load<DetailData>>(Load.Loading, id, tick) {
        value = try {
            val all = if (movie) vm.repo.movies() else vm.repo.animes()
            val a = vm.repo.find(id, movie)
            if (a == null) Load.Fail else Load.Ok(DetailData(a, if (movie) listOf(movieEpisode(a)) else vm.repo.episodes(id), all))
        } catch (e: Exception) { Load.Fail }
    }
    var dl by remember { mutableStateOf<Pair<Content, Episode>?>(null) }
    var seasonsSheet by remember { mutableStateOf(false) }
    LoadBox(state, { tick++ }) { d ->
        val a = d.a
        LaunchedEffect(a.titleAr) { onTitle(a.titleAr) }
        val sn = if (movie) emptyList() else vm.uc.seasonsOf(a, d.el)
        val grp = if (movie) emptyList() else vm.uc.groupOf(a, d.all)
        val last = user.hist.find { it.id == id && it.epId.isNotEmpty() }
        val lastEp = d.el.find { it.id == last?.epId }
        var cur by rememberSaveable(id) {
            mutableStateOf(if (sn.any { it.n == seasonArg }) seasonArg else (lastEp?.season ?: sn.firstOrNull()?.n ?: 1))
        }
        val watched = (user.watched[id].orEmpty() + user.hist.filter { it.id == id && it.epId.isNotEmpty() }.map { it.epId }).toSet()
        val list = if (movie) d.el else d.el.filter { it.season == cur }
        var hideFiller by rememberSaveable(id) { mutableStateOf(false) }
        val shown = if (hideFiller) list.filter { !it.filler } else list
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { go("detail/${if (movie) "movie" else "anime"}/$id") }) { Text(if (movie) "تفاصيل الفيلم" else "تفاصيل الأنمي") }
                    if (grp.isNotEmpty()) FilledTonalButton(onClick = { seasonsSheet = true }) { Text("المواسم") }
                }
            }
            if (sn.size > 1) item {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sn) { s -> Chip(s.title, selected = s.n == cur, onClick = { cur = s.n }) }
                }
            }
            if (list.any { it.filler }) item {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip(if (hideFiller) "إظهار الفلر" else "إخفاء الفلر", selected = hideFiller, onClick = { hideFiller = !hideFiller }) }
                }
            }
            if (list.isEmpty()) item { EmptyBox("لا توجد حلقات في هذا الموسم بعد") }
            var lastArc = ""
            shown.forEach { e ->
              if (e.arc.isNotBlank() && e.arc != lastArc) item(key = "arc_${e.id}") {
                  Text("أرك: ${e.arc}", color = af.ac, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
              }
              lastArc = e.arc
              item(key = e.id) {
                val pr = vm.progress(user, id, e.id)
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(af.s2).clickable { go(watchRoute(a, e)) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(af.sk), contentAlignment = Alignment.Center) {
                            if (e.number > 0) Text("${e.number}") else Icon(Icons.Rounded.Movie, null)
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(if (e.number > 0) "الحلقة ${e.number}" else e.title.ifEmpty { "مشاهدة الفيلم" }, fontWeight = FontWeight.Medium)
                                if (e.filler) FillerBadge()
                            }
                            if (e.number > 0 && e.title.isNotEmpty()) Text(e.title, color = af.mu, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (e.id in watched) Icon(Icons.Rounded.Check, null, tint = af.ac)
                        IconButton(onClick = { go(watchRoute(a, e)) }) { Icon(Icons.Rounded.PlayArrow, "مشاهدة", tint = af.ac) }
                        IconButton(onClick = { dl = a to e }) { Icon(Icons.Rounded.Download, "تحميل") }
                    }
                    if (pr > 0) LinearProgressIndicator(progress = { pr / 100f }, Modifier.fillMaxWidth().height(3.dp), color = af.ac, trackColor = af.sk)
                }
              }
            }
        }
        if (seasonsSheet) SeasonsSheet(a, grp, sn, toEps = true, go = go) { seasonsSheet = false }
    }
    dl?.let { (a, e) -> DownloadSheet(vm, a, e) { dl = null } }
}

/** Small "filler" badge shown next to filler episodes. */
@Composable
fun FillerBadge() {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color(0x33FF8A3D)).padding(horizontal = 8.dp, vertical = 1.dp),
    ) { Text("فلر", color = androidx.compose.ui.graphics.Color(0xFFFFB27A), fontSize = 11.sp) }
}
