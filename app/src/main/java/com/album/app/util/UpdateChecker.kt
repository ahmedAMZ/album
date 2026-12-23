package com.album.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.album.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val apkUrl: String,
    val size: Long,
    val notes: String,
)

/**
 * Self-update through the project's GitHub releases.
 *
 * Every CI build publishes an APK plus a tiny `update.json` ({"versionCode":..,"versionName":..}) to a release
 * (the rolling "latest" build or a tagged one). The app asks GitHub for the newest releases, picks the highest
 * versionCode and offers it when it is newer than the installed one. All builds are signed with the same key, so the
 * downloaded APK installs over the current app as a normal update and keeps all data.
 */
object UpdateChecker {
    private const val PREFS = "updates"
    private const val CHECK_EVERY_MS = 10 * 60 * 1000L        // coming back to the app: at most every 10 minutes
    private const val SNOOZE_MS = 2 * 60 * 60 * 1000L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    fun installedCode(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Used when the app comes back to the screen: at most every 10 minutes. Opening the app always checks. */
    fun due(ctx: Context): Boolean = System.currentTimeMillis() - prefs(ctx).getLong("last_check", 0L) > CHECK_EVERY_MS

    /** "Later" hides the same update for two hours. */
    fun snoozed(ctx: Context, code: Long): Boolean {
        val p = prefs(ctx)
        return p.getLong("snoozed_code", -1L) == code && System.currentTimeMillis() - p.getLong("snoozed_at", 0L) < SNOOZE_MS
    }

    fun snooze(ctx: Context, code: Long) {
        prefs(ctx).edit().putLong("snoozed_code", code).putLong("snoozed_at", System.currentTimeMillis()).apply()
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "Album-Updater")
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    sealed interface CheckResult {
        data class Newer(val info: UpdateInfo) : CheckResult
        object UpToDate : CheckResult
        object Failed : CheckResult              // offline, GitHub unreachable, ...
        object NotConfigured : CheckResult       // built without a GitHub repository (local build)
    }

    /** Manual check ("Check for updates" in the settings): tells the user exactly what happened. */
    suspend fun checkNow(ctx: Context): CheckResult = withContext(Dispatchers.IO) {
        val repo = BuildConfig.UPDATE_REPO
        if (repo.isBlank()) return@withContext CheckResult.NotConfigured
        try {
            val best = queryBest(repo)
            prefs(ctx).edit().putLong("last_check", System.currentTimeMillis()).apply()
            if (best != null && best.versionCode > installedCode(ctx)) CheckResult.Newer(best) else CheckResult.UpToDate
        } catch (_: Throwable) {
            CheckResult.Failed
        }
    }

    /** The newest release when it is newer than the installed app, otherwise null (also null when offline). */
    suspend fun check(ctx: Context): UpdateInfo? = (checkNow(ctx) as? CheckResult.Newer)?.info

    /** The release with the highest versionCode, whether or not it is newer than the installed app. Throws when offline. */
    private fun queryBest(repo: String): UpdateInfo? {
        val releases = JSONArray(httpGet("https://api.github.com/repos/$repo/releases?per_page=8"))
        var best: UpdateInfo? = null
        for (i in 0 until releases.length()) {
            val rel = releases.getJSONObject(i)
            if (rel.optBoolean("draft")) continue
            val assets = rel.optJSONArray("assets") ?: continue
            var apk: JSONObject? = null
            var meta: JSONObject? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val n = a.optString("name")
                if (n.endsWith(".apk")) apk = a else if (n == "update.json") meta = a
            }
            if (apk == null) continue
            var code = -1L
            var name = ""
            var metaNotes = ""
            val metaUrl = meta?.optString("browser_download_url").orEmpty()
            if (metaUrl.isNotEmpty()) {
                runCatching {
                    val m = JSONObject(httpGet(metaUrl))
                    code = m.getLong("versionCode")
                    name = m.optString("versionName")
                    val ar = java.util.Locale.getDefault().language == "ar"
                    metaNotes = m.optString(if (ar) "notes_ar" else "notes_en").ifBlank { m.optString("notes_en") }.trim()
                }
            }
            if (code < 0) {
                // releases made before update.json existed: "Album-1.0.57.apk" -> build number 57
                Regex("""Album-1\.0\.(\d+)\.apk""").matchEntire(apk.optString("name"))?.let {
                    code = it.groupValues[1].toLong()
                    name = "1.0.$code"
                }
            }
            if (code < 0) continue
            if (best == null || code > best.versionCode) {
                val notes = metaNotes.ifBlank { if (rel.optBoolean("prerelease")) "" else rel.optString("body").trim().take(600) }
                best = UpdateInfo(name.ifBlank { code.toString() }, code, apk.getString("browser_download_url"), apk.optLong("size"), notes)
            }
        }
        return best
    }

    /** Downloads the APK into the app's cache; [onProgress] gets (bytes so far, total bytes or -1). */
    suspend fun download(ctx: Context, info: UpdateInfo, onProgress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name != "Album-${info.versionCode}.apk") it.delete() }
        val target = File(dir, "Album-${info.versionCode}.apk")
        if (target.exists() && info.size > 0 && target.length() == info.size) return@withContext target
        val part = File(dir, "Album-${info.versionCode}.apk.part")
        val c = URL(info.apkUrl).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Album-Updater")
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: info.size.takeIf { it > 0 } ?: -1L
            var done = 0L
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var last = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        if (now - last > 100_000_000L) { onProgress(done, total); last = now }
                    }
                }
            }
            if (total > 0 && part.length() != total) throw java.io.IOException("incomplete download")
            onProgress(done, total)
            if (!part.renameTo(target)) throw java.io.IOException("rename failed")
            target
        } catch (t: Throwable) {
            part.delete()
            throw t
        } finally {
            c.disconnect()
        }
    }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Android asks once to allow this app to install apps; this opens that screen. */
    fun openInstallSettings(ctx: Context) {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
        val activity = ctx.findActivity()
        if (activity == null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { (activity ?: ctx).startActivity(i) } catch (_: Exception) {}
    }

    /** Hands the downloaded APK to Android's installer. */
    fun install(ctx: Context, apk: File): Boolean {
        if (!apk.exists()) return false
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val activity = ctx.findActivity()
        if (activity == null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { (activity ?: ctx).startActivity(i); true } catch (_: Exception) { false }
    }
}
