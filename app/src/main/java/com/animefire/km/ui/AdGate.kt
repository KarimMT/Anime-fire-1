package com.animefire.km.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import com.unity3d.mediation.LevelPlay
import com.unity3d.mediation.LevelPlayAdError
import com.unity3d.mediation.LevelPlayAdInfo
import com.unity3d.mediation.LevelPlayConfiguration
import com.unity3d.mediation.LevelPlayInitError
import com.unity3d.mediation.LevelPlayInitListener
import com.unity3d.mediation.LevelPlayInitRequest
import com.unity3d.mediation.rewarded.LevelPlayReward
import com.unity3d.mediation.rewarded.LevelPlayRewardedAd
import com.unity3d.mediation.rewarded.LevelPlayRewardedAdListener

/** Ad prompt before the 1st, 6th, 11th… new episode/chapter since the app was opened. */
private object AdState { val seen = HashMap<String, MutableSet<String>>() }

private tailrec fun Context.activity(): Activity? =
    this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * LevelPlay rewarded ads. Ads are voluntary support only; they never gate access to the episode.
 * rads_game holds the LevelPlay App Key, rads_unit holds the LevelPlay rewarded Ad Unit ID.
 * All functions are called on the main thread, and LevelPlay delivers its callbacks there.
 */
private object Rewarded {
    private class Request(val activity: Activity, val fail: (String) -> Unit, val done: () -> Unit)

    private var initialized = false
    private var initializing = false
    private var loading = false
    private var ad: LevelPlayRewardedAd? = null
    private var unit = ""
    private var pending: Request? = null   // the user tapped the button and is waiting
    private var showing: Request? = null

    fun preload(activity: Activity, st: AppSettings) {
        try {
            if (initialized) {
                load(st.adsPlacement)
                return
            }
            if (initializing) return
            initializing = true
            val request = LevelPlayInitRequest.Builder(st.adsGame).build()
            LevelPlay.init(activity.applicationContext, request, object : LevelPlayInitListener {
                override fun onInitSuccess(configuration: LevelPlayConfiguration) {
                    initializing = false
                    initialized = true
                    load(st.adsPlacement)
                }

                override fun onInitFailed(error: LevelPlayInitError) {
                    initializing = false
                    fail("init: $error")
                }
            })
        } catch (e: Exception) {
            initializing = false
            fail("init: ${e.message}")
        }
    }

    fun show(activity: Activity, st: AppSettings, fail: (String) -> Unit, done: () -> Unit) {
        pending = Request(activity, fail, done)
        preload(activity, st)
        showIfReady()
    }

    fun cancel() {
        pending = null
    }

    private fun load(adUnit: String) {
        if (ad == null || unit != adUnit) {
            unit = adUnit
            loading = false
            ad = LevelPlayRewardedAd(adUnit).also { it.setListener(listener) }
        }
        val current = ad ?: return
        if (current.isAdReady()) {
            showIfReady()
        } else if (!loading) {
            loading = true
            current.loadAd()
        }
    }

    private fun showIfReady() {
        val request = pending ?: return
        val current = ad ?: return
        if (!current.isAdReady()) return
        pending = null
        if (request.activity.isFinishing || request.activity.isDestroyed) return
        showing = request
        try {
            current.showAd(request.activity)
        } catch (e: Exception) {
            showing = null
            request.fail("show: ${e.message}")
        }
    }

    private fun fail(message: String) {
        val request = pending ?: return
        pending = null
        request.fail(message)
    }

    private val listener = object : LevelPlayRewardedAdListener {
        override fun onAdLoaded(adInfo: LevelPlayAdInfo) {
            loading = false
            showIfReady()
        }

        override fun onAdLoadFailed(error: LevelPlayAdError) {
            loading = false
            fail("load: $error")
        }

        override fun onAdDisplayed(adInfo: LevelPlayAdInfo) = Unit
        override fun onAdClicked(adInfo: LevelPlayAdInfo) = Unit
        override fun onAdInfoChanged(adInfo: LevelPlayAdInfo) = Unit
        override fun onAdRewarded(reward: LevelPlayReward, adInfo: LevelPlayAdInfo) = Unit

        override fun onAdDisplayFailed(error: LevelPlayAdError, adInfo: LevelPlayAdInfo) {
            val request = showing
            showing = null
            request?.fail?.invoke("show: $error")
        }

        // The episode is available whether or not the ad was completed.
        override fun onAdClosed(adInfo: LevelPlayAdInfo) {
            val request = showing
            showing = null
            request?.done?.invoke()
        }
    }
}

@Composable
fun AdGate(st: AppSettings, kind: String, key: String, content: @Composable () -> Unit) {
    val activity = LocalContext.current.activity()
    val seen = AdState.seen.getOrPut(kind) { mutableSetOf() }
    var allowed by remember(key) { mutableStateOf(false) }
    var loading by remember(key) { mutableStateOf(false) }
    val due = st.adsOn && st.adsGame.isNotBlank() && st.adsPlacement.isNotBlank() && activity != null && key !in seen && seen.size % 5 == 0

    if (allowed || !due) {
        SideEffect {
            seen.add(key)
            allowed = true
        }
        content()
        return
    }

    var error by remember(key) { mutableStateOf<String?>(null) }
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
                error?.let {
                    Text(
                        "تعذّر عرض الإعلان\n$it",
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
                        error = null
                        Rewarded.show(activity!!, st, { loading = false; error = it }) {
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
                    Text(if (error == null) "إلغاء" else "متابعة بدون إعلان")
                }
            }
        },
        confirmButton = {},
    )
}
