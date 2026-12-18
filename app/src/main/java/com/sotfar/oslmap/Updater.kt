package com.sotfar.oslmap

import android.app.Activity
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Update app": looks at the latest GitHub Release of the app's repository,
 * and if its version is newer, downloads the .apk attached to it and opens the Android installer.
 * Releases are tagged like v1.0.1; the APK must be signed with the same key as the installed app.
 */
object Updater {
    const val REPO = "shirokihdenis81-debug/OpenDeckGTG"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(val version: String, val notes: String, val apkUrl: String)

    /** silent = automatic check on start: say nothing unless there is a new version. */
    fun check(a: Activity, silent: Boolean) {
        val current = currentVersion(a)
        if (!silent) toast(a, "Checking for updates…")
        Thread {
            val r = try { latest() } catch (e: Exception) {
                if (!silent) a.runOnUiThread { problem(a, "Could not check for updates", "${e.message ?: e.javaClass.simpleName}\n\nCheck the internet and try again.") }
                return@Thread
            }
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                when {
                    r == null -> if (!silent) toast(a, "No releases yet")
                    newer(r.version, current) -> AlertDialog.Builder(a)
                        .setTitle("Update available: ${r.version}")
                        .setMessage("Installed: $current\n\n${r.notes.take(800)}")
                        .setPositiveButton("Update") { _, _ -> download(a, r) }
                        .setNegativeButton("Later", null).show()
                    else -> if (!silent) toast(a, "You have the latest version ($current)")
                }
            }
        }.start()
    }

    private fun latest(): Release? {
        val c = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 15000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "OpenDeckGTG-app")
        }
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode != 200) throw RuntimeException("GitHub answered ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = j.optJSONArray("assets")
            var url = ""
            if (assets != null) for (i in 0 until assets.length()) {
                val o = assets.getJSONObject(i)
                if (o.optString("name").endsWith(".apk", ignoreCase = true)) { url = o.optString("browser_download_url"); break }
            }
            if (url.isBlank()) return null
            return Release(j.optString("tag_name").removePrefix("v"), j.optString("body"), url)
        } finally { c.disconnect() }
    }

    private fun download(a: Activity, r: Release) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(a).setTitle("Allow updates")
                .setMessage("To install the update, allow OpenDeckGTG to install apps on the next screen, then tap Update again.")
                .setPositiveButton("Continue") { _, _ ->
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                }.setNegativeButton("Later", null).show()
            return
        }
        @Suppress("DEPRECATION")
        val pd = ProgressDialog(a).apply { setTitle("Downloading ${r.version}"); setProgressStyle(ProgressDialog.STYLE_HORIZONTAL); max = 100; setCancelable(false); show() }
        Thread {
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = File(dir, "OpenDeckGTG-${r.version}.apk")
                var url = URL(r.apkUrl)
                var c = url.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "OpenDeckGTG-app")
                var hops = 0
                while (c.responseCode in 300..399 && hops++ < 5) {   // GitHub redirects to its file storage
                    url = URL(url, c.getHeaderField("Location")); c.disconnect()
                    c = url.openConnection() as HttpURLConnection
                }
                if (c.responseCode != 200) throw RuntimeException("download answered ${c.responseCode}")
                val total = c.contentLengthLong
                c.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) { val p = (done * 100 / total).toInt(); a.runOnUiThread { pd.progress = p } }
                    }
                } }
                c.disconnect()
                a.runOnUiThread { pd.dismiss(); install(a, f) }
            } catch (e: Exception) {
                a.runOnUiThread { pd.dismiss(); problem(a, "Could not download the update", e.message ?: e.javaClass.simpleName) }
            }
        }.start()
    }

    private fun install(a: Activity, f: File) {
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        a.startActivity(i)
    }

    fun currentVersion(a: Activity): String =
        try { a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" }

    /** "1.0.10" > "1.0.9" */
    fun newer(remote: String, local: String): Boolean {
        val r = remote.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val l = local.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val x = r.getOrElse(i) { 0 }; val y = l.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun toast(a: Activity, t: String) = Toast.makeText(a, t, Toast.LENGTH_SHORT).show()
    private fun problem(a: Activity, t: String, d: String) { AlertDialog.Builder(a).setTitle(t).setMessage(d).setPositiveButton("OK", null).show() }
}
