package com.animefire.km.cast

import android.content.Context
import android.content.ContextWrapper
import androidx.fragment.app.FragmentActivity
import androidx.mediarouter.app.MediaRouteDialogFactory
import androidx.media3.common.MimeTypes
import com.google.android.gms.cast.framework.CastContext

object CastHelper {
    @Volatile private var failed = false

    /** Returns null when Google Play Services / Cast is unavailable (e.g. Huawei, emulators); the app then simply hides the Cast button. */
    fun get(ctx: Context): CastContext? {
        if (failed) return null
        return try { CastContext.getSharedInstance(ctx.applicationContext) } catch (e: Throwable) { failed = true; null }
    }

    private fun Context.fragmentActivity(): FragmentActivity? {
        var c: Context? = this
        while (c is ContextWrapper) { if (c is FragmentActivity) return c; c = c.baseContext }
        return null
    }

    /** Opens the standard "Cast to" device chooser. */
    fun showChooser(ctx: Context, cc: CastContext) {
        val act = ctx.fragmentActivity() ?: return
        val selector = cc.mergedSelector ?: return
        if (act.supportFragmentManager.isStateSaved) return
        val f = MediaRouteDialogFactory.getDefault().onCreateChooserDialogFragment()
        f.routeSelector = selector
        f.show(act.supportFragmentManager, "cast_chooser")
    }

    fun deviceName(cc: CastContext?): String =
        cc?.sessionManager?.currentCastSession?.castDevice?.friendlyName.orEmpty()

    fun stop(cc: CastContext?) { cc?.sessionManager?.endCurrentSession(true) }

    /** The Cast receiver needs an explicit MIME type. */
    fun mimeFor(url: String): String {
        val p = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            p.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            p.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            p.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
            p.endsWith(".mp3") -> MimeTypes.AUDIO_MPEG
            p.endsWith(".m4a") || p.endsWith(".aac") -> MimeTypes.AUDIO_AAC
            else -> MimeTypes.VIDEO_MP4
        }
    }
}
