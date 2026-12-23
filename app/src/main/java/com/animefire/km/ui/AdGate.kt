package com.animefire.km.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.animefire.km.data.AppSettings
import com.startapp.sdk.adsbase.Ad
import com.startapp.sdk.adsbase.StartAppAd
import com.startapp.sdk.adsbase.StartAppSDK
import com.startapp.sdk.adsbase.adlisteners.AdDisplayListener
import com.startapp.sdk.adsbase.adlisteners.AdEventListener
import com.startapp.sdk.adsbase.adlisteners.VideoListener

/** Ad prompt before the 1st, 6th, 11th… new episode/chapter since the app was opened. */
private object AdState { val seen = HashMap<String, MutableSet<String>>() }

private tailrec fun Context.activity(): Activity? =
    this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * Start.io rewarded video. Ads are voluntary support only; they never gate access to the episode.
 * rads_game holds the Start.io App ID, rads_test turns on test ads.
 * All functions are called on the main thread.
 */
private object Rewarded {
    private class Request(val activity: Activity, val fail: () -> Unit, val done: () -> Unit)

    private const val TIMEOUT_MS = 20_000L
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { fail() }

    private var initialized = false
    private var initializing = false
    private var loading = false
    private var ad: StartAppAd? = null
    private var pending: Request? = null   // the user tapped the button and is waiting
    private var showing: Request? = null

    fun preload(activity: Activity, st: AppSettings) {
        try {
            if (initialized) {
                load(activity)
                return
            }
            if (initializing) return
            initializing = true
            StartAppAd.disableSplash()
            StartAppSDK.setTestAdsEnabled(st.adsTest)
            StartAppSDK.initParams(activity.applicationContext, st.adsGame.trim())
                .setReturnAdsEnabled(false)
                .setCallback {
                    handler.post {
                        initializing = false
                        initialized = true
                        load(activity)
                    }
                }
                .init()
        } catch (e: Exception) {
            initializing = false
            fail()
        }
    }

    fun show(activity: Activity, st: AppSettings, fail: () -> Unit, done: () -> Unit) {
        cancel()
        pending = Request(activity, fail, done)
        handler.postDelayed(timeout, TIMEOUT_MS)
        preload(activity, st)
        showIfReady()
    }

    fun cancel() {
        handler.removeCallbacks(timeout)
        pending = null
    }

    private fun load(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (ad?.isReady == true) {
            showIfReady()
            return
        }
        if (loading) return
        loading = true
        // A Start.io ad object can be shown only once, so every load uses a new one.
        val next = StartAppAd(activity)
        ad = next
        next.loadAd(StartAppAd.AdMode.REWARDED_VIDEO, object : AdEventListener {
            override fun onReceiveAd(received: Ad) {
                loading = false
                showIfReady()
            }

            override fun onFailedToReceiveAd(failed: Ad?) {
                loading = false
                ad = null
                fail()
            }
        })
    }

    private fun showIfReady() {
        val request = pending ?: return
        val current = ad ?: return
        if (!current.isReady) return
        cancel()
        ad = null
        if (request.activity.isFinishing || request.activity.isDestroyed) return
        showing = request
        try {
            // Required for rewarded video. The episode opens on close, completed or not.
            current.setVideoListener(VideoListener { })
            val shown = current.showAd(object : AdDisplayListener {
                override fun adDisplayed(displayed: Ad?) = Unit
                override fun adClicked(clicked: Ad?) = Unit
                override fun adHidden(hidden: Ad?) {
                    val finished = showing
                    showing = null
                    finished?.done?.invoke()
                }

                override fun adNotDisplayed(notShown: Ad?) = showFailed()
            })
            if (!shown) showFailed()
        } catch (e: Exception) {
            showFailed()
        }
    }

    private fun showFailed() {
        val request = showing
        showing = null
        request?.fail?.invoke()
    }

    private fun fail() {
        val request = pending ?: return
        cancel()
        request.fail()
    }
}

@Composable
fun AdGate(st: AppSettings, kind: String, key: String, content: @Composable () -> Unit) {
    val activity = LocalContext.current.activity()
    val seen = AdState.seen.getOrPut(kind) { mutableSetOf() }
    var allowed by remember(key) { mutableStateOf(false) }
    var loading by remember(key) { mutableStateOf(false) }
    val due = st.adsOn && st.adsGame.isNotBlank() && activity != null && key !in seen && seen.size % 5 == 0

    if (allowed || !due) {
        SideEffect {
            seen.add(key)
            allowed = true
        }
        content()
        return
    }

    var error by remember(key) { mutableStateOf(false) }
    DisposableEffect(key) {
        Rewarded.preload(activity!!, st)
        onDispose { Rewarded.cancel() }
    }

    val skip = {
        Rewarded.cancel()
        seen.add(key)
        allowed = true
    }

    AlertDialog(
        onDismissRequest = { skip() },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Keep the admin-managed Firebase message and sticker exactly as configured.
                Text(
                    st.adsMsg.ifEmpty { "شاهد إعلاناً قصيراً لدعم التطبيق" },
                    textAlign = TextAlign.Center
                )
                if (st.adsSticker.isNotEmpty()) {
                    AsyncImage(
                        st.adsSticker,
                        null,
                        Modifier.padding(top = 12.dp).size(160.dp)
                    )
                }
                if (error) {
                    Text(
                        "تعذّر عرض الإعلان",
                        Modifier.padding(top = 12.dp),
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    enabled = !loading,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        loading = true
                        error = false
                        Rewarded.show(activity!!, st, { loading = false; error = true }) {
                            loading = false
                            seen.add(key)
                            allowed = true
                        }
                    }
                ) {
                    Text(if (loading) "جارٍ التحميل…" else "مشاهدة الإعلان")
                }
                TextButton(
                    onClick = { skip() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (error) "متابعة بدون إعلان" else "إلغاء")
                }
            }
        },
        confirmButton = {},
    )
}
