package com.animefire.km.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import coil.ImageLoader
import coil.request.ImageRequest
import com.animefire.km.AnimeFireApp
import com.animefire.km.MainActivity
import com.animefire.km.R
import java.util.concurrent.TimeUnit

/** Background check for new episodes / anime (native replacement for the web notification feed). */
class NotifyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as AnimeFireApp).container
        return try {
            if (c.repo.settings(fresh = true).maint) return Result.success()
            val u = c.store.snapshot()
            if (u.nSeen == 0L) { // first run: only start counting from now
                c.store.updateNow { it.copy(nSeen = System.currentTimeMillis()) }
                return Result.success()
            }
            val last = maxOf(u.nLast, u.nSeen)
            val fresh = c.useCases.feed().filter { it.ts > last }
            if (fresh.isNotEmpty() && NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) {
                val loader = ImageLoader(applicationContext)
                fresh.take(5).forEach { x ->
                    val bmp = try {
                        val r = loader.execute(ImageRequest.Builder(applicationContext).data(x.poster).allowHardware(false).build())
                        (r.drawable as? BitmapDrawable)?.bitmap
                    } catch (e: Exception) { null }
                    val intent = Intent(applicationContext, MainActivity::class.java)
                        .putExtra("route", x.route).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    val pi = PendingIntent.getActivity(applicationContext, x.key.hashCode(), intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    val n = NotificationCompat.Builder(applicationContext, CHANNEL)
                        .setSmallIcon(R.drawable.ic_stat).setContentTitle(x.title).setContentText(x.sub)
                        .setLargeIcon(bmp).setContentIntent(pi).setAutoCancel(true).build()
                    try { NotificationManagerCompat.from(applicationContext).notify(x.key.hashCode(), n) } catch (_: SecurityException) {}
                }
                c.store.updateNow { it.copy(nLast = fresh.first().ts) }
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val CHANNEL = "new_content"

        fun createChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(CHANNEL, "حلقات وأنميات جديدة", NotificationManager.IMPORTANCE_DEFAULT)
                ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
            }
        }

        /** Immediate one-off check (called when the app starts) so new content is announced without waiting 15 min. */
        fun checkNow(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<NotifyWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("af_notify_now", ExistingWorkPolicy.REPLACE, req)
        }

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<NotifyWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("af_notify", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
