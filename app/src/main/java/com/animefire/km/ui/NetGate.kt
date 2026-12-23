package com.animefire.km.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

enum class NetState { OK, OFFLINE }

private fun manager(ctx: Context) = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

/** A running VPN counts as a network error, the same as having no connection. */
fun netNow(ctx: Context): NetState {
    val cm = manager(ctx)
    val active = cm.getNetworkCapabilities(cm.activeNetwork) ?: return NetState.OFFLINE
    if (active.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return NetState.OFFLINE
    return if (active.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) NetState.OK else NetState.OFFLINE
}

/** Checked every 2 seconds; a single failed check (switching Wi-Fi / mobile data) is ignored. */
@Composable
fun rememberNetState(): MutableState<NetState> {
    val ctx = LocalContext.current
    val state = remember { mutableStateOf(netNow(ctx)) }
    LaunchedEffect(Unit) {
        var fails = 0
        while (true) {
            delay(2000)
            if (netNow(ctx) == NetState.OK) { fails = 0; state.value = NetState.OK }
            else if (++fails >= 2) state.value = NetState.OFFLINE
        }
    }
    return state
}

@Composable
fun NetworkErrorScreen(onRetry: () -> Unit, onDownloads: () -> Unit) {
    val af = LocalAf.current
    Surface(Modifier.fillMaxSize(), color = af.bg, contentColor = af.fg) {
        Column(Modifier.padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.WifiOff, null, Modifier.size(80.dp), tint = af.ac)
            Spacer(Modifier.height(18.dp))
            Text("خطأ في الشبكة", fontSize = 22.sp)
            Text("تحقق من اتصالك بالإنترنت ثم أعد المحاولة.",
                Modifier.padding(vertical = 12.dp), color = af.mu, textAlign = TextAlign.Center)
            Button(onClick = onRetry) { Text("إعادة المحاولة") }
            TextButton(onClick = onDownloads) { Text("الذهاب إلى التحميلات") }
        }
    }
}
