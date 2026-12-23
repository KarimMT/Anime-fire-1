package com.animefire.km.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.animefire.km.data.DlState
import com.animefire.km.data.DownloadEngine
import com.animefire.km.data.LocalDownloads
import com.animefire.km.presentation.AppViewModel
import kotlinx.coroutines.delay

/** Downloads manager: progress, size, offline play and delete. */
@Composable
fun DownloadsScreen(vm: AppViewModel, go: (String) -> Unit) {
    val user by vm.user.collectAsState()
    val ctx = LocalContext.current
    val af = LocalAf.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(800); tick++ } }
    val list = user.dls
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyBox("لا توجد تحميلات بعد") }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { DownloadEngine.pauseAll(ctx); tick++ }) { Text("إيقاف الكل مؤقتاً") }
                TextButton(onClick = {
                    list.forEach { LocalDownloads.delete(ctx, it.id + "|" + it.epId) }
                    vm.clearList("dls")
                }) { Text("مسح الكل (مع حذف الملفات)") }
            }
        }
        items(list, key = { it.id + "|" + it.epId }) { c ->
            val key = c.id + "|" + c.epId
            val st = remember(tick, key) { LocalDownloads.state(ctx, key) }
            val route = if (c.epId.isNotEmpty()) "watch/${c.kind}/${c.id}/${c.epId}" else cardRoute(c)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(af.s2).clickable { go(route) }.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Poster(c.poster, c.id, Modifier.size(width = 56.dp, height = 80.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(c.title, maxLines = 1)
                    if (c.badge.isNotEmpty()) Text(c.badge, color = af.mu)
                    when (st) {
                        is DlState.Done -> Text("محمّل • " + LocalDownloads.fmtSize(st.size) + " • يعمل بدون إنترنت", color = af.ac)
                        is DlState.Running -> {
                            Text(
                                "جارٍ التحميل ${st.pct}%" + (if (st.total > 0) " • ${LocalDownloads.fmtSize(st.got)} / ${LocalDownloads.fmtSize(st.total)}" else "") +
                                    (if (st.speed > 0) " • ${LocalDownloads.fmtSpeed(st.speed)}" else ""), color = af.mu,
                            )
                            LinearProgressIndicator(progress = { st.pct / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                        is DlState.Paused -> {
                            Text("متوقف مؤقتاً ${st.pct}%" + (if (st.total > 0) " • ${LocalDownloads.fmtSize(st.got)} / ${LocalDownloads.fmtSize(st.total)}" else ""), color = af.mu)
                            LinearProgressIndicator(progress = { st.pct / 100f }, modifier = Modifier.fillMaxWidth())
                        }
                        is DlState.Failed -> Text("فشل التحميل • اضغط ▶ لإعادة المحاولة من حيث توقف", color = Color(0xFFE5484D))
                        is DlState.Missing -> Text("الملف غير موجود • المشاهدة أونلاين فقط", color = af.mu)
                    }
                }
                when (st) {
                    is DlState.Running -> IconButton(onClick = { DownloadEngine.pause(ctx, key); tick++ }) { Icon(Icons.Rounded.Pause, "إيقاف مؤقت") }
                    is DlState.Paused, is DlState.Failed -> IconButton(onClick = { DownloadEngine.resume(ctx, key); tick++ }) { Icon(Icons.Rounded.PlayArrow, "استئناف") }
                    else -> {}
                }
                IconButton(onClick = { LocalDownloads.delete(ctx, key); vm.removeFrom("dls", c) }) {
                    Icon(Icons.Rounded.Delete, "حذف")
                }
            }
        }
    }
}
