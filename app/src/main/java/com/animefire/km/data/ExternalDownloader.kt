package com.animefire.km.data

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Hands a direct link to an installed download manager (ADM first, then IDM). */
object ExternalDownloader {
    private val PKGS = listOf(
        "com.dv.adm.pay" to "ADM Pro", "com.dv.adm" to "ADM",
        "idm.internet.download.manager.plus" to "IDM+", "idm.internet.download.manager" to "IDM",
    )

    private fun installed(ctx: Context, pkg: String) =
        try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    fun available(ctx: Context): List<String> = PKGS.filter { installed(ctx, it.first) }.map { it.second }

    /** Returns true if a download manager took the link; otherwise opens the system chooser and returns false. */
    fun send(ctx: Context, url: String, title: String): Boolean {
        for ((pkg, _) in PKGS) {
            if (!installed(ctx, pkg)) continue
            for (typed in listOf(false, true)) {
                try {
                    val i = Intent(Intent.ACTION_VIEW).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (typed) i.setDataAndType(Uri.parse(url), "video/*") else i.data = Uri.parse(url)
                    i.putExtra("title", title)
                    ctx.startActivity(i)
                    return true
                } catch (_: Exception) {
                }
            }
        }
        try {
            ctx.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "اختر مدير التحميل").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
        return false
    }

    fun mode(ctx: Context): String = ctx.getSharedPreferences("af_dl_mode", Context.MODE_PRIVATE).getString("mode", "in") ?: "in"
    fun setMode(ctx: Context, m: String) { ctx.getSharedPreferences("af_dl_mode", Context.MODE_PRIVATE).edit().putString("mode", m).apply() }
}
