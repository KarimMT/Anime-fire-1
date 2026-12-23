package com.animefire.km.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.animefire.km.MainActivity
import com.animefire.km.R
import kotlinx.coroutines.*

/** Keeps downloads alive in the background and shows progress with a pause action. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var ticker: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        if (intent?.action == ACT_PAUSE_ALL) DownloadEngine.pauseAll(this)
        ServiceCompat.startForeground(this, NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (ticker == null) ticker = scope.launch {
            while (isActive) {
                delay(1000)
                if (DownloadEngine.activeCount() == 0) {
                    ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    break
                }
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, build())
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun build(): Notification {
        val keys = DownloadEngine.activeKeys()
        var got = 0L; var tot = 0L; var unknown = false
        keys.forEach { k -> DownloadEngine.prog(k)?.let { p -> got += p.got; if (p.total > 0) tot += p.total else unknown = true } }
        val pct = if (tot > 0 && !unknown) (got * 100 / tot).toInt().coerceIn(0, 100) else -1
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(ACT_PAUSE_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = (if (keys.size > 1) "جارٍ تحميل ${keys.size} ملفات" else "جارٍ التحميل") + if (pct >= 0) " • $pct%" else ""
        return NotificationCompat.Builder(this, CH).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Anime Fire").setContentText(text)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, "إيقاف مؤقت", pause).build()
    }

    companion object {
        const val CH = "af_downloads"
        private const val NOTIF_ID = 7001
        private const val ACT_PAUSE_ALL = "com.animefire.km.PAUSE_ALL"

        fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(CH, "التحميلات", NotificationManager.IMPORTANCE_LOW))
            }
        }

        fun sync(ctx: Context) {
            if (DownloadEngine.activeCount() == 0) return
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) } catch (_: Exception) {}
        }
    }
}
