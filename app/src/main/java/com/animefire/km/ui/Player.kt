package com.animefire.km.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.*
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.animefire.km.cast.CastHelper
import com.google.android.gms.cast.framework.CastState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val EMBED_HOSTS = Regex("youtube\\.com|youtu\\.be|drive\\.google|vimeo\\.com|dailymotion\\.com|streamable\\.com|mp4upload\\.com|streamtape\\.|facebook\\.com|fb\\.watch|ok\\.ru|dropbox\\.com/s/.*\\?preview", RegexOption.IGNORE_CASE)

/** "video" | "hls" | "dash" | "auto" are played natively; "external" (embed pages) can only run in a browser. */
fun srcKind(s: com.animefire.km.data.Source): String {
    val u = s.url; val t = s.type.lowercase(); val path = u.substringBefore('?').substringBefore('#').lowercase()
    return when {
        com.animefire.km.data.Extractors.isPage(u) -> "video"
        EMBED_HOSTS.containsMatchIn(u) -> "external"
        t == "external" || t == "iframe" || t == "embed" -> "external"
        t == "hls" || Regex("\\.m3u8", RegexOption.IGNORE_CASE).containsMatchIn(u) -> "hls"
        t == "dash" || Regex("\\.mpd(\\?|#|$)", RegexOption.IGNORE_CASE).containsMatchIn(u) -> "dash"
        t == "mp4" || t == "direct" || Regex("\\.(mp4|m4v|webm|mov|mkv|ogv|ogg|mp3|m4a|aac|wav|flac)$").containsMatchIn(path) -> "video"
        else -> "auto"
    }
}

fun fmtTime(ms: Long): String {
    val t = (ms.coerceAtLeast(0) / 1000).toInt(); val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
    return (if (h > 0) "$h:" + m.toString().padStart(2, '0') else "$m") + ":" + s.toString().padStart(2, '0')
}

@Composable
fun FullscreenEffect(fullscreen: Boolean) {
    val ctx = LocalContext.current
    DisposableEffect(fullscreen) {
        val act = ctx as? Activity
        if (act != null && fullscreen) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val c = WindowCompat.getInsetsController(act.window, act.window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (act != null) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(act.window, act.window.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
private val RESIZE_MODES = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL)
private val RESIZE_LABELS = listOf("ملائم للشاشة", "تكبير (قص الأطراف)", "تمديد")
private val SUB_SCALES = listOf("صغير" to 0.8f, "عادي" to 1f, "كبير" to 1.3f, "كبير جداً" to 1.6f)

private class TrackOpt(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean)

private fun trackOpts(tracks: Tracks, type: Int): List<TrackOpt> {
    val out = ArrayList<TrackOpt>()
    tracks.groups.filter { it.type == type }.forEach { g ->
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
                ?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale("ar")).ifBlank { it } }
            val base = f.label?.takeIf { it.isNotBlank() } ?: lang ?: "مسار ${out.size + 1}"
            val extra = if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 2) " (${f.channelCount}ch)" else ""
            out += TrackOpt(g, i, base + extra, g.isTrackSelected(i))
        }
    }
    return out
}

@OptIn(androidx.media3.common.util.UnstableApi::class)
private fun buildExo(ctx: android.content.Context, headers: Map<String, String> = emptyMap()): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setUserAgent(BROWSER_UA).setDefaultRequestProperties(headers).setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
    val renderers = DefaultRenderersFactory(ctx).setEnableDecoderFallback(true)
    val load = DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 90_000, 1_500, 3_000).build()
    return ExoPlayer.Builder(ctx, renderers)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory { com.animefire.km.data.MegaRoutingDataSource(DefaultDataSource.Factory(ctx, http).createDataSource()) }))
        .setLoadControl(load)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()
}

private fun subMime(subtitle: String): String {
    val p = subtitle.substringBefore('?')
    return when {
        p.endsWith(".srt", true) -> MimeTypes.APPLICATION_SUBRIP
        p.endsWith(".ass", true) || p.endsWith(".ssa", true) -> MimeTypes.TEXT_SSA
        else -> MimeTypes.TEXT_VTT
    }
}

private fun subConfig(subtitle: String, label: String) = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle))
    .setMimeType(subMime(subtitle)).setLanguage("ar").setLabel(label.ifEmpty { "العربية" })
    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()

private fun localItem(url: String, subtitle: String, subLabel: String): MediaItem {
    val b = MediaItem.Builder().setUri(Uri.parse(normSrc(url)))
    if (safeUrlOk(subtitle)) b.setSubtitleConfigurations(listOf(subConfig(subtitle, subLabel)))
    return b.build()
}

/** Chromecast item: explicit MIME type is mandatory; the default receiver only renders WebVTT subtitles. */
private fun castItem(url: String, subtitle: String, subLabel: String, title: String): MediaItem {
    val u = normSrc(url)
    val b = MediaItem.Builder().setUri(Uri.parse(u)).setMimeType(CastHelper.mimeFor(u))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
    if (safeUrlOk(subtitle) && subMime(subtitle) == MimeTypes.TEXT_VTT) b.setSubtitleConfigurations(listOf(subConfig(subtitle, subLabel)))
    return b.build()
}

@OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun NativePlayer(
    url: String, subtitle: String, subLabel: String, title: String, startMs: Long, speed: Float, ccOn: Boolean,
    hasNext: Boolean, fullscreen: Boolean, modifier: Modifier = Modifier,
    onToggleFullscreen: () -> Unit, onSpeed: (Float) -> Unit, onCc: (Boolean) -> Unit,
    onProgress: (Long, Long) -> Unit, onEnded: () -> Unit, onNext: () -> Unit, onFail: () -> Unit,
    // qualities offered by the source itself (anime3rb): (label, size) pairs, index of the playing one, pick callback
    srcQualities: List<Pair<String, String>> = emptyList(), srcQualityCur: Int = -1, onSrcQuality: (Int) -> Unit = {},
) {
    val af = LocalAf.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val progressCb by rememberUpdatedState(onProgress)
    val endedCb by rememberUpdatedState(onEnded)
    val speedNow by rememberUpdatedState(speed)

    // ---- players: local ExoPlayer + optional Chromecast player (null when Play Services / Cast is unavailable) ----
    val castCtx = remember { CastHelper.get(ctx) }
    val castPlayer = remember(castCtx, url, subtitle) { castCtx?.takeIf { !url.startsWith("mega:") }?.let { CastPlayer(it) } }
    var casting by remember(castPlayer) { mutableStateOf(castPlayer?.isCastSessionAvailable == true) }
    val exo = remember(url, subtitle) {
        buildExo(ctx, com.animefire.km.data.Extractors.headersFor(url)).apply {
            setMediaItem(localItem(url, subtitle, subLabel), startMs)
            if (castPlayer?.isCastSessionAvailable != true) { prepare(); playWhenReady = true }
        }
    }
    val player: Player = if (casting && castPlayer != null) castPlayer else exo
    val deviceName = remember(casting) { CastHelper.deviceName(castCtx) }

    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var failed by remember(url) { mutableStateOf(false) }
    var errInfo by remember { mutableStateOf("") }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var controls by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(false) }
    var inPip by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var menu by remember { mutableStateOf("") }
    var touch by remember { mutableIntStateOf(0) }
    var hud by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(false) }
    var resize by remember { mutableIntStateOf(0) }
    var subScale by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(hud) { if (hud.isNotEmpty()) { delay(900); hud = "" } }

    // ---- hand-off between local playback and Chromecast (position is carried over) ----
    DisposableEffect(castPlayer) {
        val cp = castPlayer
        if (cp != null) {
            fun toCast() {
                val at = if (exo.playbackState != Player.STATE_IDLE) exo.currentPosition else startMs
                exo.pause(); exo.stop()
                cp.setMediaItem(castItem(url, subtitle, subLabel, title), at)
                cp.playWhenReady = true; cp.prepare()
                casting = true
            }
            fun toLocal() {
                val at = cp.currentPosition.coerceAtLeast(0L)
                exo.setMediaItem(localItem(url, subtitle, subLabel), at)
                exo.playWhenReady = true; exo.prepare()
                casting = false
            }
            cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = toCast()
                override fun onCastSessionUnavailable() = toLocal()
            })
            if (cp.isCastSessionAvailable) toCast()
        }
        onDispose { cp?.setSessionAvailabilityListener(null) }
    }
    DisposableEffect(exo, castPlayer) {
        onDispose {
            val a: Player = if (casting && castPlayer != null) castPlayer else exo
            progressCb(a.currentPosition, a.duration.coerceAtLeast(0))
            exo.release(); castPlayer?.release()
        }
    }

    // ---- listener for whichever player is active (with automatic retry on flaky networks) ----
    DisposableEffect(player) {
        var retries = 0
        playing = player.isPlaying; tracks = player.currentTracks; failed = false
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) retries = 0
                if (state == Player.STATE_ENDED) endedCb()
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player === exo) {
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { exo.seekToDefaultPosition(); exo.prepare(); return }
                    val transient = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                    if (transient && retries < 3) { retries++; val n = retries; scope.launch { delay(1200L * n); exo.prepare() }; return }
                }
                errInfo = "رمز الخطأ: " + error.errorCode   // messages can contain host names
                failed = true
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        player.addListener(l)
        player.setPlaybackSpeed(speedNow)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !ccOn).build()
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(ccOn, player) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !ccOn).build()
    }
    LaunchedEffect(player) {
        var last = System.currentTimeMillis()
        while (true) {
            pos = player.currentPosition; dur = player.duration.let { if (it == C.TIME_UNSET) 0L else it }
            if (player.isPlaying && System.currentTimeMillis() - last > 4000) { last = System.currentTimeMillis(); progressCb(pos, dur) }
            delay(400)
        }
    }
    // never spin forever
    LaunchedEffect(player, buffering, playing) { if (buffering && !playing && !casting) { delay(45_000); errInfo = "انتهت مهلة التحميل"; player.stop(); failed = true } }
    LaunchedEffect(failed) { if (failed) onFail() }
    LaunchedEffect(controls, playing, touch) { if (controls && playing) { delay(3500); controls = false } }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, inPip) {
        // keep playing in the background only while casting; otherwise pause when the app leaves the screen
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && !inPip && !casting) exo.pause() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    DisposableEffect(ctx) {
        val act = ctx as? ComponentActivity
        val cb = Consumer<PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode }
        act?.addOnPictureInPictureModeChangedListener(cb)
        onDispose { act?.removeOnPictureInPictureModeChangedListener(cb) }
    }

    val videoTracks = remember(tracks) {
        tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { Triple(g, it, g.getTrackFormat(it).height) }
        }.filter { it.third > 0 }.distinctBy { it.third }.sortedByDescending { it.third }
    }
    val audioOpts = remember(tracks) { trackOpts(tracks, C.TRACK_TYPE_AUDIO) }
    val textOpts = remember(tracks) { trackOpts(tracks, C.TRACK_TYPE_TEXT) }
    val hasSubs = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.background(Color.Black).pointerInput(player) {
            var boosted = false
            detectTapGestures(
                onPress = { tryAwaitRelease(); if (boosted) { boosted = false; player.setPlaybackSpeed(speedNow) } },
                onLongPress = { if (!locked && !inPip) { boosted = true; player.setPlaybackSpeed(2f); hud = "⏩ 2x" } },
                onTap = { controls = !controls; touch++ },
                onDoubleTap = { o ->
                    if (!locked) {
                        val d = if (o.x < size.width / 2) -10_000L else 10_000L
                        player.seekTo((player.currentPosition + d).coerceIn(0, if (dur > 0) dur else Long.MAX_VALUE)); controls = true; touch++
                    }
                },
            )
        }.pointerInput(player, locked) {
            if (locked) return@pointerInput
            // vertical swipe: left half = brightness, right half = volume
            var left = true
            var volAcc = 0f
            detectVerticalDragGestures(
                onDragStart = { o ->
                    left = o.x < size.width / 2
                    val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    volAcc = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()
                },
                onVerticalDrag = { change, dy ->
                    change.consume()
                    val frac = -dy / size.height * 1.3f
                    if (left) {
                        val w = (ctx as? Activity)?.window
                        if (w != null) {
                            val lp = w.attributes
                            val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
                            val nv = (cur + frac).coerceIn(0.02f, 1f)
                            lp.screenBrightness = nv; w.attributes = lp
                            hud = "السطوع ${(nv * 100).toInt()}%"
                        }
                    } else {
                        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()
                        volAcc = (volAcc + frac * max).coerceIn(0f, max)
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(volAcc), 0)
                        hud = "الصوت ${(volAcc / max * 100).toInt()}%"
                    }
                },
            )
        }.pointerInput(player, locked) {
            if (locked) return@pointerInput
            // horizontal swipe: scrub through the video
            var base = 0L
            var acc = 0f
            var target = 0L
            detectHorizontalDragGestures(
                onDragStart = { base = player.currentPosition; acc = 0f; target = base },
                onDragEnd = { player.seekTo(target); touch++ },
                onHorizontalDrag = { change, dx ->
                    change.consume()
                    acc += dx
                    val d = player.duration.let { if (it == C.TIME_UNSET || it < 0) Long.MAX_VALUE else it }
                    target = (base + (acc / size.width * 90_000f).toLong()).coerceIn(0L, d)
                    hud = (if (target >= base) "⏩ " else "⏪ ") + fmtTime(target)
                },
            )
        }) {
            AndroidView(factory = { c ->
                PlayerView(c).apply {
                    useController = false; keepScreenOn = true; setPlayer(exo)
                    subtitleView?.setStyle(CaptionStyleCompat(
                        android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null))
                }
            }, update = { v ->
                v.player = exo
                v.resizeMode = RESIZE_MODES[resize]
                v.subtitleView?.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subScale)
            }, modifier = Modifier.fillMaxSize())

            if (casting) Column(Modifier.align(Alignment.Center).padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.CastConnected, null, tint = af.ac, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(6.dp))
                Text("يتم العرض على ${deviceName.ifEmpty { "Chromecast" }}", color = Color.White, fontSize = 14.sp)
            }
            if (buffering && !failed) CircularProgressIndicator(Modifier.align(Alignment.Center).size(40.dp), color = af.ac)
            if (hud.isNotEmpty()) Box(
                Modifier.align(Alignment.TopCenter).padding(top = 48.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 8.dp)
            ) { Text(hud, color = Color.White) }
            if (failed) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("تعذّر تشغيل هذا السيرفر", color = Color.White)
                if (errInfo.isNotBlank()) Text(errInfo.take(160), color = Color(0xFFBBBBBB), fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = { failed = false; player.prepare(); player.playWhenReady = true }) { Text("إعادة المحاولة") }
            }

            // screen lock: only a small unlock button is shown, every gesture is ignored
            if (locked && controls && !inPip) Box(
                Modifier.align(Alignment.CenterEnd).padding(16.dp).clip(CircleShape).background(Color(0x99000000))
                    .clickable { locked = false; controls = true; touch++ }.padding(12.dp)
            ) { Icon(Icons.Rounded.LockOpen, "فتح القفل", tint = Color.White) }

            if (controls && !inPip && !locked) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent, Color(0xCC000000)))))
                // top bar
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = Color.White, fontSize = 14.sp, maxLines = 1, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    if (castCtx != null && castPlayer != null) IconButton(onClick = { if (casting) menu = "cast" else CastHelper.showChooser(ctx, castCtx) }) {
                        Icon(if (casting) Icons.Rounded.CastConnected else Icons.Rounded.Cast, "بث إلى التلفاز", tint = if (casting) af.ac else Color.White)
                    }
                    IconButton(onClick = { resize = (resize + 1) % RESIZE_MODES.size; hud = RESIZE_LABELS[resize]; touch++ }) { Icon(Icons.Rounded.AspectRatio, "أبعاد الفيديو", tint = Color.White) }
                    IconButton(onClick = { locked = true; controls = false }) { Icon(Icons.Rounded.Lock, "قفل الشاشة", tint = Color.White) }
                    TextButton(onClick = { player.seekTo(player.currentPosition + 85_000); touch++ }) { Text("+85", color = Color.White) }
                }
                // center
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)); touch++ }) { Icon(Icons.Rounded.Replay10, "رجوع 10 ثوان", tint = Color.White, modifier = Modifier.size(34.dp)) }
                    Box(Modifier.size(58.dp).clip(CircleShape).background(Color(0x66000000)).clickable { if (player.isPlaying) player.pause() else player.play(); touch++ }, contentAlignment = Alignment.Center) {
                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "إيقاف مؤقت" else "تشغيل", tint = Color.White, modifier = Modifier.size(36.dp))
                    }
                    IconButton(onClick = { player.seekTo(player.currentPosition + 10_000); touch++ }) { Icon(Icons.Rounded.Forward10, "تقديم 10 ثوان", tint = Color.White, modifier = Modifier.size(34.dp)) }
                }
                // bottom
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(fmtTime(if (dragging) (dragValue * dur).toLong() else pos), color = Color.White, fontSize = 11.sp)
                        Slider(
                            value = if (dragging) dragValue else if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                            onValueChange = { dragging = true; dragValue = it; touch++ },
                            onValueChangeFinished = { player.seekTo((dragValue * dur).toLong()); dragging = false },
                            modifier = Modifier.weight(1f).height(24.dp).padding(horizontal = 6.dp),
                            colors = SliderDefaults.colors(thumbColor = af.ac, activeTrackColor = af.ac, inactiveTrackColor = Color(0x55FFFFFF)),
                        )
                        Text(fmtTime(dur), color = Color.White, fontSize = 11.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!casting) IconButton(onClick = { muted = !muted; exo.volume = if (muted) 0f else 1f }) { Icon(if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp, "الصوت", tint = Color.White) }
                            if (hasNext) IconButton(onClick = onNext) { Icon(Icons.Rounded.SkipNext, "الحلقة التالية", tint = Color.White) }
                            if (hasSubs) IconButton(onClick = { onCc(!ccOn) }) { Icon(Icons.Rounded.ClosedCaption, "الترجمة", tint = if (ccOn) af.ac else Color.White) }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (srcQualities.size > 1) TextButton(onClick = { menu = "srcq" }) { Text(srcQualities.getOrNull(srcQualityCur)?.first ?: "الجودة", color = Color.White) }
                            TextButton(onClick = { menu = "speed" }) { Text("${fmtSpeed(speed)}x", color = Color.White) }
                            IconButton(onClick = { menu = "settings" }) { Icon(Icons.Rounded.Settings, "الإعدادات", tint = Color.White) }
                            if (Build.VERSION.SDK_INT >= 26 && !casting) IconButton(onClick = {
                                (ctx as? Activity)?.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
                            }) { Icon(Icons.Rounded.PictureInPictureAlt, "صورة داخل صورة", tint = Color.White) }
                            IconButton(onClick = onToggleFullscreen) { Icon(if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, "ملء الشاشة", tint = Color.White) }
                        }
                    }
                }
            }
        }

        if (menu == "settings") AlertDialog(
            onDismissRequest = { menu = "" }, confirmButton = {}, title = { Text("الإعدادات") },
            text = {
                Column {
                    SettingRow("السرعة", "${fmtSpeed(speed)}x") { menu = "speed" }
                    if (srcQualities.size > 1) SettingRow("الجودة", srcQualities.getOrNull(srcQualityCur)?.first ?: "") { menu = "srcq" }
                    else if (videoTracks.size > 1) SettingRow("الجودة", videoTracks.firstOrNull { it.first.isTrackSelected(it.second) }?.let { "${it.third}" } ?: "تلقائي") { menu = "quality" }
                    if (audioOpts.size > 1) SettingRow("الصوت", audioOpts.firstOrNull { it.selected }?.label ?: "") { menu = "audio" }
                    if (textOpts.isNotEmpty()) SettingRow("الترجمة", if (!ccOn) "إيقاف" else textOpts.firstOrNull { it.selected }?.label ?: "") { menu = "subs" }
                    if (hasSubs) SettingRow("حجم الترجمة", SUB_SCALES.firstOrNull { it.second == subScale }?.first ?: "") { menu = "subsize" }
                    SettingRow("أبعاد الفيديو", RESIZE_LABELS[resize]) { resize = (resize + 1) % RESIZE_MODES.size; hud = RESIZE_LABELS[resize]; menu = "" }
                }
            },
        )
        if (menu == "speed") PickDialog("السرعة", listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).map { "${fmtSpeed(it)}x" to it }, speed, { menu = "" }) { player.setPlaybackSpeed(it); onSpeed(it); menu = "" }
        if (menu == "srcq") PickDialog(
            "الجودة", srcQualities.mapIndexed { i, q -> (if (q.second.isNotEmpty()) "${q.first}  ·  ${q.second}" else q.first) to i },
            srcQualityCur, { menu = "" },
        ) { i -> menu = ""; if (i != srcQualityCur) onSrcQuality(i) }
        if (menu == "quality") {
            val opts = listOf("تلقائي" to -1) + videoTracks.mapIndexed { i, t -> "${t.third}" to i }
            PickDialog("الجودة", opts, -2, { menu = "" }) { i ->
                val p = player.trackSelectionParameters.buildUpon()
                if (i < 0) p.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                else { val t = videoTracks[i]; p.setOverrideForType(TrackSelectionOverride(t.first.mediaTrackGroup, listOf(t.second))) }
                player.trackSelectionParameters = p.build(); menu = ""
            }
        }
        if (menu == "audio") PickDialog("الصوت", audioOpts.mapIndexed { i, t -> t.label to i }, audioOpts.indexOfFirst { it.selected }, { menu = "" }) { i ->
            val t = audioOpts[i]
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, listOf(t.index))).build()
            menu = ""
        }
        if (menu == "subs") PickDialog("الترجمة", listOf("إيقاف" to -1) + textOpts.mapIndexed { i, t -> t.label to i }, if (!ccOn) -1 else textOpts.indexOfFirst { it.selected }, { menu = "" }) { i ->
            if (i < 0) onCc(false)
            else {
                val t = textOpts[i]
                onCc(true)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, listOf(t.index))).build()
            }
            menu = ""
        }
        if (menu == "subsize") PickDialog("حجم الترجمة", SUB_SCALES, subScale, { menu = "" }) { subScale = it; menu = "" }
        if (menu == "cast") AlertDialog(
            onDismissRequest = { menu = "" },
            title = { Text("البث على ${deviceName.ifEmpty { "Chromecast" }}") },
            text = { Text("الفيديو يعمل الآن على التلفاز، ويمكنك التحكم به من هنا.") },
            confirmButton = { TextButton(onClick = { CastHelper.stop(castCtx); menu = "" }) { Text("إيقاف البث") } },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("إغلاق") } },
        )
    }
}

private fun fmtSpeed(v: Float) = if (v % 1f == 0f) v.toInt().toString() else v.toString()

@Composable
private fun SettingRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Text(value, color = LocalAf.current.ac)
    }
}

private fun safeUrlOk(u: String) = u.startsWith("http://", true) || u.startsWith("https://", true)

@Composable
private fun <T> PickDialog(title: String, opts: List<Pair<String, T>>, current: T, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, confirmButton = {}, title = { Text(title) },
        text = {
            Column {
                opts.forEach { (label, v) ->
                    Text(label, Modifier.fillMaxWidth().clickable { onPick(v) }.padding(vertical = 12.dp),
                        color = if (v == current) LocalAf.current.ac else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Normal)
                }
            }
        },
    )
}
