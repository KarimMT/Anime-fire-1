package com.animefire.km.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.animefire.km.R
import com.animefire.km.data.AppSettings
import com.animefire.km.data.FeedItem
import com.animefire.km.data.UserData
import com.animefire.km.data.safeUrl
import com.animefire.km.presentation.AppViewModel

@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.logo_white), "Anime Fire", modifier, colorFilter = ColorFilter.tint(LocalAf.current.fg), contentScale = ContentScale.Fit)
}

@Composable
fun MaintenanceScreen(msg: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        AppLogo(Modifier.width(200.dp).height(120.dp))
        Spacer(Modifier.height(16.dp))
        Text(msg.ifEmpty { "التطبيق تحت الصيانة" }, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
    }
}

/** Forced-update and announcement dialogs driven by the admin panel settings. */
@Composable
fun MessagesHost(vm: AppViewModel, st: AppSettings, user: UserData, watching: Boolean) {
    if (watching) return
    val ctx = LocalContext.current
    val force = st.updOn && st.updVersion > com.animefire.km.data.APP_VERSION
    if (force) {
        AlertDialog(
            onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Icon(Icons.Rounded.Download, null) },
            title = { Text(st.updTitle.ifEmpty { "تحديث جديد متوفر" }) },
            text = { Text(st.updMsg.ifEmpty { "يجب تحديث التطبيق للمتابعة." }) },
            confirmButton = { if (safeUrl(st.updUrl).isNotEmpty()) Button(onClick = { openExternal(ctx, st.updUrl) }) { Text("تحديث الآن") } },
        )
        return
    }
    if (st.annOn && st.annId.isNotEmpty() && user.annSeen != st.annId && (st.annText.isNotEmpty() || st.annImage.isNotEmpty())) {
        AlertDialog(
            onDismissRequest = { vm.dismissAnnouncement(st.annId) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (st.annText.isNotEmpty()) Text(st.annText)
                    if (safeUrl(st.annImage).isNotEmpty()) AsyncImage(st.annImage, null, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.FillWidth)
                    if (safeUrl(st.annLink).isNotEmpty()) FilledTonalButton(onClick = { openExternal(ctx, st.annLink) }) {
                        Icon(Icons.Rounded.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("فتح الرابط")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.dismissAnnouncement(st.annId) }) { Text("إغلاق") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsSheet(vm: AppViewModel, feed: List<FeedItem>, seenAt: Long, go: (String) -> Unit, onDismiss: () -> Unit) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; toast(ctx, if (it) "تم تفعيل الإشعارات" else "لم يتم السماح") }
    DisposableEffect(Unit) { onDispose { vm.markNotesSeen() } }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = af.nav) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("الإشعارات", style = MaterialTheme.typography.titleLarge)
            if (!granted) FilledTonalButton(onClick = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }, Modifier.fillMaxWidth().padding(vertical = 10.dp)) { Text("تفعيل إشعارات الحلقات الجديدة") }
            val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
            if (!ignoring) FilledTonalButton(onClick = {
                try {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + ctx.packageName)))
                } catch (e: Exception) {
                    try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
                }
                ignoring = pm.isIgnoringBatteryOptimizations(ctx.packageName)
            }, Modifier.fillMaxWidth().padding(bottom = 10.dp)) { Text("السماح بالعمل في الخلفية (لوصول الإشعارات والتطبيق مغلق)") }
            if (feed.isEmpty()) EmptyBox("لا توجد إشعارات") else LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(feed, key = { it.key }) { x ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (x.ts > seenAt) af.sk else af.s2).clickable { onDismiss(); go(x.route) }.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Poster(x.poster, x.key, Modifier.size(width = 44.dp, height = 62.dp).clip(RoundedCornerShape(8.dp)))
                        Column { Text(x.title, maxLines = 1); Text(x.sub, color = af.mu) }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(vm: AppViewModel, user: UserData, onDismiss: () -> Unit) {
    val af = LocalAf.current
    AlertDialog(
        onDismissRequest = onDismiss, confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } }, title = { Text("الإعدادات") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("المظهر", color = af.mu)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("داكن", selected = user.theme != "light") { vm.setTheme("dark") }
                    Chip("فاتح", selected = user.theme == "light") { vm.setTheme("light") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(user.autoplay, { vm.setAutoplay(it) }); Spacer(Modifier.width(8.dp)); Text("تشغيل الحلقة التالية تلقائياً")
                }
            }
        },
    )
}
