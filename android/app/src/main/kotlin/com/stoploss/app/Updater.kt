package com.stoploss.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.stoploss.core.httpGet
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Finds newer builds in the repo's releases and installs them. */
object Updater {
    const val REPO = "vijayakanth06/stoploss-alerts"
    private val NAME = Regex("^StopLoss-(\\d+)\\.apk$")

    fun current(ctx: Context): Int {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    }

    fun versionName(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /**
     * (build number, download address) of the newest APK, or null. Reads a small version.txt from the release first:
     * a plain download, which GitHub doesn't limit the way it limits its API on shared phone networks.
     */
    fun latest(): Pair<Int, String>? {
        runCatching {
            val n = httpGet("https://github.com/$REPO/releases/download/android-latest/version.txt", emptyMap(), "GitHub").trim().toInt()
            return n to "https://github.com/$REPO/releases/download/android-latest/StopLoss-$n.apk"
        }
        return latestFromApi()
    }

    private fun latestFromApi(): Pair<Int, String>? {
        val json = JSONObject(httpGet("https://api.github.com/repos/$REPO/releases/latest", mapOf("Accept" to "application/vnd.github+json"), "GitHub"))
        val assets = json.optJSONArray("assets") ?: return null
        return (0 until assets.length()).mapNotNull { i ->
            val a = assets.getJSONObject(i)
            NAME.find(a.optString("name"))?.groupValues?.get(1)?.toIntOrNull()?.let { it to a.getString("browser_download_url") }
        }.maxByOrNull { it.first }
    }

    /** Returns an error to show, or null. */
    fun check(ctx: Context): String? = try {
        val l = latest()
        Store.setUpdate(if (l != null && l.first > current(ctx)) l else null)
        null
    } catch (e: Exception) { "Couldn't reach GitHub. Try again in a minute." }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun allowInstalls(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Downloads the APK (call off the main thread) and opens Android's installer. */
    fun downloadAndInstall(ctx: Context, url: String, progress: (Float) -> Unit) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "StopLoss.apk")
        var c = URL(url).openConnection() as HttpURLConnection
        var hops = 0
        while (c.responseCode in 300..399 && hops++ < 5) { // GitHub sends the file from another address
            val next = c.getHeaderField("Location"); c.disconnect()
            c = URL(next).openConnection() as HttpURLConnection
        }
        if (c.responseCode !in 200..299) throw IllegalStateException("Download failed (${c.responseCode})")
        val total = c.contentLengthLong
        c.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    if (total > 0) progress(done / total.toFloat())
                }
            }
        }
        c.disconnect()
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
