package com.animefire.km.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** A file download that started inside the in-app browser: the URL plus the headers the server expects. */
class CapturedDownload(val url: String, val headers: Map<String, String>, val mime: String, val disposition: String)

private const val WEB_UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

/**
 * Full-screen browser used by the internal download when no direct link could be extracted: the user opens the
 * host page, presses its download button, and the moment the page starts a file download it is handed to
 * [onCaptured] (with cookies / referer / user agent) so the in-app downloader can take over.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppBrowserDialog(startUrl: String, onCaptured: (CapturedDownload) -> Unit, onClose: () -> Unit) {
    val af = LocalAf.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var pageTitle by remember { mutableStateOf("") }
    val capturedCb by rememberUpdatedState(onCaptured)
    var fired by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { val w = web; if (w != null && w.canGoBack()) w.goBack() else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = af.bg) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, null, tint = af.fg) }
                    Text(
                        "تحميل", Modifier.weight(1f), color = af.fg, fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = { web?.reload() }) { Icon(Icons.Rounded.Refresh, null, tint = af.fg) }
                }
                if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text(
                    "اضغط زر التحميل في الصفحة، وسيبدأ التحميل داخل التطبيق ويظهر في «تحميلاتي».",
                    color = af.mu, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        val wv = WebView(ctx)
                        wv.settings.javaScriptEnabled = true
                        wv.settings.domStorageEnabled = true
                        wv.settings.userAgentString = WEB_UA
                        wv.settings.builtInZoomControls = true
                        wv.settings.displayZoomControls = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                        wv.webViewClient = object : WebViewClient() {
                            // keep http(s) inside the browser; ignore intent:// market:// and other app schemes (ad redirects)
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val u = request.url.toString()
                                return !(u.startsWith("http://") || u.startsWith("https://"))
                            }
                            override fun onPageFinished(view: WebView, url: String?) { pageTitle = view.title.orEmpty() }
                        }
                        wv.webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                        }
                        wv.setDownloadListener { dlUrl, userAgent, contentDisposition, mimetype, _ ->
                            if (!fired && (dlUrl.startsWith("http://") || dlUrl.startsWith("https://"))) {
                                fired = true
                                val cookie = CookieManager.getInstance().getCookie(dlUrl).orEmpty()
                                val h = linkedMapOf("User-Agent" to userAgent.orEmpty().ifBlank { WEB_UA })
                                if (cookie.isNotEmpty()) h["Cookie"] = cookie
                                val ref = wv.url.orEmpty().ifBlank { startUrl }
                                h["Referer"] = ref
                                capturedCb(CapturedDownload(dlUrl, h, mimetype.orEmpty(), contentDisposition.orEmpty()))
                            }
                        }
                        web = wv
                        wv.loadUrl(startUrl)
                        wv
                    },
                    onRelease = { it.stopLoading(); it.destroy(); web = null },
                )
            }
        }
    }
}
