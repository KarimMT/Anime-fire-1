package com.animefire.km.ui

import androidx.compose.foundation.border
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.animefire.km.data.MediaCard
import com.animefire.km.presentation.Load

fun hue(s: String): Float = s.fold(7) { h, ch -> (h * 31 + ch.code) % 360 }.toFloat()

fun fmtRating(r: Double): String = if (r % 1.0 == 0.0) r.toInt().toString() else r.toString()

val STATUS = mapOf("ongoing" to "مستمر", "completed" to "منتهي", "upcoming" to "قادم")
val FORMAT = mapOf("tv" to "مسلسل", "ova" to "OVA", "ona" to "ONA", "special" to "خاص", "animation" to "أنيميشن")
val SEASON_NAME = mapOf("winter" to "شتاء", "spring" to "ربيع", "summer" to "صيف", "fall" to "خريف")

fun toast(ctx: Context, m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()

/** Opens [url] in a browser outside the app and always lets the user pick which browser (default is not forced). */
fun openInBrowser(ctx: Context, url: String) {
    try {
        val uri = Uri.parse(url)
        val pkgs = ctx.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), android.content.pm.PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }.distinct().filter { it != ctx.packageName }
            // download managers (ADM / IDM) first, then every other browser
            .sortedBy { p -> listOf("com.dv.adm.pay", "com.dv.adm", "idm.internet.download.manager.plus", "idm.internet.download.manager").indexOf(p).let { if (it < 0) 99 else it } }
        val targets = pkgs.map { Intent(Intent.ACTION_VIEW, uri).setPackage(it) }
        val chooser = if (targets.isEmpty()) Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "اختر المتصفح")
        else Intent.createChooser(targets.first(), "اختر المتصفح")
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf<android.os.Parcelable>(*targets.drop(1).toTypedArray()))
        ctx.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        toast(ctx, "تعذّر فتح الرابط")
    }
}

fun openExternal(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        toast(ctx, "تعذّر فتح الرابط")
    }
}

@Composable
fun Poster(url: String, id: String, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    val h = hue(id)
    Box(modifier.background(Brush.linearGradient(listOf(Color.hsl(h, .45f, .30f), Color.hsl((h + 50) % 360, .40f, .14f))))) {
        if (url.isNotEmpty()) AsyncImage(model = url, contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize())
    }
}

@Composable
fun PosterCard(c: MediaCard, onClick: () -> Unit, width: Dp = 112.dp, progress: Int? = null) {
    val af = LocalAf.current
    Column(Modifier.width(width).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp))) {
            val meta = rememberMeta(c.title)
            val rating = meta?.score ?: c.rating
            Poster(meta.coverOr(c.poster), c.id, Modifier.fillMaxSize())
            if (rating > 0) Row(
                Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Star, null, tint = Color(0xFFFFC857), modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(2.dp))
                Text(fmtRating(rating), color = Color.White, fontSize = 11.sp)
            }
            if (c.badge.isNotEmpty()) Text(
                c.badge, color = af.bg, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(af.ac).padding(horizontal = 7.dp, vertical = 2.dp),
            )
            if (progress != null && progress > 0) LinearProgressIndicator(
                progress = { progress / 100f }, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                color = af.ac, trackColor = Color(0x55000000),
            )
        }
        Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, lineHeight = 16.sp,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp), color = af.fg)
    }
}

/** "Continue watching": wide rectangular card, title, episode number and a progress line showing where you stopped. */
@Composable
fun ContinueCard(c: MediaCard, progress: Int, onClick: () -> Unit, width: Dp = 250.dp) {
    val af = LocalAf.current
    val ep = when {
        c.epNum > 0 -> "الحلقة ${c.epNum}"
        c.badge.isNotEmpty() -> c.badge
        c.kind == "movie" -> "فيلم"
        else -> ""
    }
    Row(Modifier.width(width).height(96.dp).clip(RoundedCornerShape(16.dp)).background(af.s2.copy(alpha = .7f)).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 12.dp).size(42.dp).clip(CircleShape).border(1.dp, af.ac, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, "تشغيل", tint = af.ac)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(c.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ep, fontSize = 11.sp, color = af.mu)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0, 100) / 100f).fillMaxHeight().background(af.ac))
            }
        }
        Poster(rememberMeta(c.title).coverOr(c.poster), c.id, Modifier.width(120.dp).fillMaxHeight())
    }
}

/** Numeric rank of a server's quality label ("1080p", "4K", "HD"...); unknown = 0. Used to order servers best-first. */
fun qualityRank(sv: com.animefire.km.data.Source): Int {
    val q = (sv.quality + " " + sv.name).lowercase()
    Regex("(\\d{3,4})\\s*p?").find(sv.quality)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
    return when {
        "4k" in q || "uhd" in q || "2160" in q -> 2160
        "fhd" in q || "1080" in q || "full hd" in q -> 1080
        "720" in q || Regex("\\bhd\\b").containsMatchIn(q) -> 720
        "480" in q || Regex("\\bsd\\b").containsMatchIn(q) -> 480
        "360" in q -> 360
        else -> 0
    }
}

/** What a server is called: its quality number, or its name (site · host) when the quality is unknown. */
fun serverLabel(sv: com.animefire.km.data.Source, index: Int): String =
    qualityRank(sv).let { if (it > 0) "$it" else sv.name.trim().ifEmpty { "سيرفر ${index + 1}" } }

/** Download row label: quality + server name, so several servers of the same quality can be told apart. */
fun downloadLabel(sv: com.animefire.km.data.Source, index: Int): String {
    val q = qualityRank(sv).let { if (it > 0) "$it" else "" }
    val n = sv.name.trim()
    return listOf(q, n).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "سيرفر ${index + 1}" }
}

@Composable
fun ServerCard(index: Int, sv: com.animefire.km.data.Source, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val af = LocalAf.current
    val fg = if (selected) af.bg else af.fg
    Box(
        modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) af.ac else af.s2).clickable(onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (sv.url.startsWith("file:")) sv.name else serverLabel(sv, index), color = fg, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SectionHeader(title: String, onMore: (() -> Unit)? = null) {
    val af = LocalAf.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(18.dp).clip(CircleShape).background(af.ac))
        Spacer(Modifier.width(8.dp))
        Text(title, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (onMore != null) Text("عرض الكل  ‹", color = af.ac, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onMore).padding(6.dp))
    }
}

@Composable
fun PosterRow(cards: List<MediaCard>, onClick: (MediaCard) -> Unit) {
    if (cards.isEmpty()) { EmptyBox("لا يوجد محتوى بعد"); return }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(cards, key = { it.id + it.epId }) { PosterCard(it, { onClick(it) }) }
    }
}

@Composable
fun EmptyBox(msg: String) {
    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        Text(msg, color = LocalAf.current.mu, textAlign = TextAlign.Center)
    }
}

@Composable
fun ErrorBox(onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("تعذّر الاتصال بالخادم", color = LocalAf.current.mu)
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(onClick = onRetry) { Text("إعادة المحاولة") }
    }
}

@Composable
fun SkeletonBox(modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(LocalAf.current.sk))
}

@Composable
fun LoadingScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LocalAf.current.ac) }
}

@Composable
fun <T> LoadBox(l: Load<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
    when (l) {
        Load.Loading -> LoadingScreen()
        Load.Fail -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorBox(onRetry) }
        is Load.Ok -> content(l.v)
    }
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: (() -> Unit)? = null) {
    val af = LocalAf.current
    val m = modifier.clip(RoundedCornerShape(20.dp)).background(if (selected) af.ac else af.s2)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(horizontal = 12.dp, vertical = 6.dp)
    Text(text, modifier = m, fontSize = 13.sp, color = if (selected) af.bg else af.tx2)
}
